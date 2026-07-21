import asyncio
import hashlib
import json
import threading
import uuid
import warnings
from datetime import datetime
from pathlib import Path

from pytapo import Tapo
from pytapo.const import CONNECTION_TIMEOUT
from pytapo.media_stream._utils import (
    generate_nonce,
    parse_http_headers,
    parse_http_response,
)
from pytapo.media_stream.crypto import AESHelper
from pytapo.media_stream.error import HttpStatusCodeException, KeyExchangeMissingException
from pytapo.media_stream.session import HttpMediaSession
from pytapo.media_stream._utils import StreamType


class _PlainMediaCrypto:
    def decrypt(self, data):
        return data

    def encrypt(self, data):
        return data


_original_aes_from_keyexchange = AESHelper.from_keyexchange_and_password


def _media_crypto_from_keyexchange(
    cls,
    key_exchange,
    cloud_password,
    super_secret_key,
    encryption_method,
):
    raw = (
        key_exchange
        if isinstance(key_exchange, str)
        else key_exchange.decode("utf-8", errors="ignore")
    )
    if 'nonce=""' in raw:
        return _PlainMediaCrypto()
    return _original_aes_from_keyexchange(
        key_exchange,
        cloud_password,
        super_secret_key,
        encryption_method,
    )


AESHelper.from_keyexchange_and_password = classmethod(_media_crypto_from_keyexchange)


async def _h200_media_start(self: HttpMediaSession) -> None:
    request_line = f"POST /stream{self.query_params_str} HTTP/1.1".encode()
    headers = {
        b"Content-Type": b"multipart/mixed;boundary=" + self.client_boundary,
        b"Connection": b"keep-alive",
        b"Content-Length": b"-1",
    }
    if self.query_params_str and "playerId" in self.query_params:
        headers[b"X-Client-UUID"] = self.query_params["playerId"].encode()

    try:
        self._reader, self._writer = await asyncio.wait_for(
            asyncio.open_connection(self.ip, self.port),
            timeout=CONNECTION_TIMEOUT,
        )
        await self._send_http_request(request_line, headers)
        data = await self._reader.readuntil(b"\r\n\r\n")
        _response_line, headers_block = data.split(b"\r\n", 1)
        response_headers = parse_http_headers(headers_block)
        content_length = int(response_headers.get("Content-Length", "0"))
        if content_length > 0:
            await self._reader.readexactly(content_length)

        self._auth_data = {
            item[0].strip().replace('"', ""): item[1].strip().replace('"', "")
            for item in (
                part.split("=")
                for part in response_headers["WWW-Authenticate"].split(" ", 1)[1].split(",")
            )
        }
        self._auth_data.update({
            "username": self.username,
            "cnonce": generate_nonce(24).decode(),
            "nc": "00000001",
            "qop": "auth",
        })
        challenge1 = hashlib.md5(
            ":".join((self.username, self._auth_data["realm"], self.hashed_password)).encode(),
        ).hexdigest()
        challenge2 = hashlib.md5(b"POST:/stream").hexdigest()
        self._auth_data["response"] = hashlib.md5(
            b":".join((
                challenge1.encode(),
                self._auth_data["nonce"].encode(),
                self._auth_data["nc"].encode(),
                self._auth_data["cnonce"].encode(),
                self._auth_data["qop"].encode(),
                challenge2.encode(),
            )),
        ).hexdigest()
        headers[b"Authorization"] = (
            'Digest username="{username}",realm="{realm}",uri="/stream",'
            'algorithm=MD5,nonce="{nonce}",nc={nc},cnonce="{cnonce}",'
            'qop={qop},response="{response}",opaque="{opaque}"'.format(
                **self._auth_data,
            ).encode()
        )
        if "Set-Cookie" in response_headers:
            headers[b"Cookie"] = response_headers["Set-Cookie"].split(";", 1)[0].encode()

        if response_headers.get("Connection", "").lower() == "close":
            self._writer.close()
            await self._writer.wait_closed()
            self._reader, self._writer = await asyncio.wait_for(
                asyncio.open_connection(self.ip, self.port),
                timeout=CONNECTION_TIMEOUT,
            )

        await self._send_http_request(request_line, headers)
        data = await self._reader.readuntil(b"\r\n\r\n")
        response_line, headers_block = data.split(b"\r\n", 1)
        _, status_code, _ = parse_http_response(response_line)
        if status_code != 200:
            raise HttpStatusCodeException(status_code)
        response_headers = parse_http_headers(headers_block)
        if "Key-Exchange" not in response_headers:
            raise KeyExchangeMissingException

        boundary = None
        if "Content-Type" in response_headers:
            try:
                boundary = next(
                    item for item in response_headers["Content-Type"].split(";")
                    if item.startswith("boundary=")
                ).split("=", 1)[1].encode()
            except Exception:
                boundary = None
        if boundary:
            self._device_boundary = boundary
        else:
            warnings.warn("H200 did not provide a media boundary; using the default.")

        self._key_exchange = response_headers["Key-Exchange"]
        self._aes = AESHelper.from_keyexchange_and_password(
            self._key_exchange.encode(),
            self.cloud_password.encode(),
            self.super_secret_key.encode(),
            self.encryptionMethod,
        )
        self._started = True
        self._response_handler_task = asyncio.create_task(
            self._device_response_handler_loop(),
        )
    except Exception:
        try:
            self._writer.close()
        except Exception:
            pass
        self._started = False
        raise


HttpMediaSession.start = _h200_media_start


def _normalize_mac(value):
    return (value or "").replace(":", "").replace("-", "").upper()


def _paired_cameras(hub):
    try:
        result = hub.executeFunction(
            "getGeneralDeviceList",
            {"general_camera_manage": {"paired_general_device_list": {}}},
        )
        cameras = result.get("general_camera_manage", {}).get(
            "paired_general_device_list", []
        )
    except Exception:
        cameras = []

    if not cameras:
        result = hub.getChildDevices()
        if isinstance(result, dict) and "childControl" in result:
            result = result["childControl"]
        cameras = result.get("child_device_list", []) if isinstance(result, dict) else []

    normalized = []
    for camera in cameras:
        normalized.append(
            {
                **camera,
                "device_id": camera.get("device_id") or camera.get("deviceId"),
                "alias": camera.get("alias") or camera.get("device_name"),
                "device_model": camera.get("device_model") or camera.get("model"),
                "mac": _normalize_mac(camera.get("mac") or camera.get("device_mac")),
            }
        )
    return normalized


def _pick_camera(cameras, device_id):
    if device_id:
        for camera in cameras:
            if camera.get("device_id") == device_id:
                return camera

    for camera in cameras:
        label = f"{camera.get('alias') or ''} {camera.get('device_model') or ''}".lower()
        if "d230" in label or "doorbell" in label:
            return camera
    return cameras[0]


def _camera_info(camera):
    return {
        "deviceId": camera.get("device_id") or "",
        "alias": camera.get("alias") or "",
        "model": camera.get("device_model") or "",
        "mac": camera.get("mac") or "",
    }


def connection_info(host, user, password, cloud_password, device_id=""):
    """Authenticate with H200 and resolve the paired camera automatically."""
    hub = Tapo(host, user, password, cloud_password)
    cameras = _paired_cameras(hub)
    if not cameras:
        raise RuntimeError("H200에서 연결된 카메라를 찾지 못했습니다.")

    camera = _pick_camera(cameras, device_id)
    camera_client = Tapo(
        host,
        user,
        password,
        cloud_password,
        childID=camera["device_id"],
    )
    camera_client.getUserID()
    return json.dumps(
        {
            "host": host,
            "deviceId": camera.get("device_id") or "",
            "alias": camera.get("alias") or "",
            "model": camera.get("device_model") or "",
            "cameras": [_camera_info(item) for item in cameras],
        },
        ensure_ascii=False,
    )


def _utc_range(date):
    start = datetime.strptime(date.replace("-", ""), "%Y%m%d")
    start = start.astimezone()
    return int(start.timestamp()), int(start.timestamp()) + 86399


def _list_recording_dates(hub, camera, date):
    result = hub.executeFunction(
        "searchDateWithVideo",
        {
            "playback": {
                "search_year_utility": {
                    "channel": [0],
                    "child_device_id": camera["device_id"],
                    "child_device_mac": camera["mac"],
                    "start_date": date.replace("-", ""),
                    "end_date": date.replace("-", ""),
                }
            }
        },
    )
    dates = []
    for row in result.get("playback", {}).get("search_results", []):
        for value in row.values():
            if isinstance(value, dict) and "date" in value:
                dates.append(value["date"])
    return sorted(set(dates))


def _list_recordings_for_day(hub, camera, date):
    start_time, end_time = _utc_range(date)
    result = hub.executeFunction(
        "searchVideoWithUTC",
        {
            "playback": {
                "search_video_with_utc": {
                    "channel": 0,
                    "child_device_id": camera["device_id"],
                    "child_device_mac": camera["mac"],
                    "start_time": start_time,
                    "end_time": end_time,
                    "start_index": 0,
                    "end_index": 999,
                    "player_id": uuid.uuid4().hex.upper(),
                }
            }
        },
    )
    clips = []
    for row in result.get("playback", {}).get("search_video_results", []):
        for value in row.values():
            if isinstance(value, dict):
                start_time = int(value["startTime"])
                end_time = int(value["endTime"])
                clips.append(
                    {
                        "startTime": start_time,
                        "endTime": end_time,
                        "duration": end_time - start_time,
                        "localTime": datetime.fromtimestamp(start_time).strftime("%H:%M:%S"),
                    }
                )
    return clips


def list_clips(host, user, password, cloud_password, date, device_id=""):
    hub = Tapo(host, user, password, cloud_password)
    cameras = _paired_cameras(hub)
    if not cameras:
        raise RuntimeError("H200에서 연결된 카메라를 찾지 못했습니다.")
    camera = _pick_camera(cameras, device_id)
    dates = _list_recording_dates(hub, camera, date)
    clips = []
    for recording_date in dates:
        clips.extend(_list_recordings_for_day(hub, camera, recording_date))
    clips.sort(key=lambda item: item["startTime"])
    return json.dumps(clips, ensure_ascii=False)


def _audio_sample_rate(camera):
    try:
        config = camera.getAudioConfig()
        value = config.get("audio_config", {}).get("microphone", {}).get("sampling_rate")
        if value is not None:
            return int(value) * 1000
    except Exception:
        pass
    return None


async def _download_ts_once(
    media_session,
    user_id,
    sample_rate,
    start_time,
    end_time,
    video_path,
    audio_path,
):
    video_file = Path(video_path)
    audio_file = Path(audio_path)
    video_file.parent.mkdir(parents=True, exist_ok=True)
    audio_file.parent.mkdir(parents=True, exist_ok=True)
    video_file.unlink(missing_ok=True)
    audio_file.unlink(missing_ok=True)

    audio_payload_type = None
    video_bytes = 0
    audio_bytes = 0
    finished = False
    async with media_session:
        payload = {
            "type": "request",
            "seq": 1,
            "params": {
                "playback": {
                    "client_id": user_id,
                    "channels": [0, 1],
                    "scale": "1/1",
                    "start_time": str(start_time),
                    "end_time": str(end_time),
                    "event_type": [1, 2],
                },
                "method": "get",
            },
        }
        stream = media_session.transceive(json.dumps(payload))
        with video_file.open("wb") as video_output, audio_file.open("wb") as audio_output:
            while True:
                try:
                    response = await asyncio.wait_for(stream.__anext__(), timeout=10)
                except StopAsyncIteration:
                    break
                except asyncio.TimeoutError:
                    break

                if response.mimetype == "video/mp2t":
                    video_output.write(response.plaintext)
                    video_bytes += len(response.plaintext)
                    if response.audioPayload:
                        audio_output.write(response.audioPayload)
                        audio_bytes += len(response.audioPayload)
                    if response.audioPayloadType is not None:
                        audio_payload_type = int(response.audioPayloadType)
                        if sample_rate is None:
                            sample_rate = 16000 if audio_payload_type == 0 else 8000
                    continue

                if response.mimetype == "application/json":
                    try:
                        message = json.loads(response.plaintext.decode())
                    except (UnicodeDecodeError, json.JSONDecodeError):
                        continue
                    params = message.get("params", {})
                    if (
                        message.get("type") == "notification"
                        and params.get("event_type") == "stream_status"
                        and params.get("status") == "finished"
                    ):
                        finished = True
                        break

    return {
        "videoBytes": video_bytes,
        "audioBytes": audio_bytes,
        "audioPayloadType": audio_payload_type,
        "audioSampleRate": sample_rate or 8000,
        "finished": finished,
    }


async def _download_ts(
    media_sessions,
    user_id,
    sample_rate,
    start_time,
    end_time,
    video_path,
    audio_path,
):
    video_file = Path(video_path)
    audio_file = Path(audio_path)
    result = None
    for attempt in range(2):
        result = await _download_ts_once(
            media_sessions[attempt],
            user_id,
            sample_rate,
            start_time,
            end_time,
            video_path,
            audio_path,
        )
        if result["finished"] or attempt == 1:
            break
        await asyncio.sleep(0.5)

    if result is None or result["videoBytes"] == 0:
        video_file.unlink(missing_ok=True)
        audio_file.unlink(missing_ok=True)
        raise RuntimeError("H200에서 영상 스트림을 받지 못했습니다.")

    return {
        "videoPath": str(video_file),
        "audioPath": str(audio_file),
        "videoBytes": result["videoBytes"],
        "audioBytes": result["audioBytes"],
        "audioPayloadType": result["audioPayloadType"],
        "audioSampleRate": result["audioSampleRate"],
    }


def _run_coroutine(function, *args):
    """Run a coroutine on the current thread's dedicated event loop."""
    loop = asyncio.new_event_loop()
    coroutine = None
    try:
        asyncio.set_event_loop(loop)
        coroutine = function(*args)
        return loop.run_until_complete(coroutine)
    finally:
        if coroutine is not None and getattr(coroutine, "cr_frame", None) is not None:
            coroutine.close()
        try:
            loop.run_until_complete(loop.shutdown_asyncgens())
        except BaseException:
            pass
        asyncio.set_event_loop(None)
        loop.close()


def _run_in_worker(function, *args):
    """Run setup and media work on a thread without an existing event loop."""
    result = []
    errors = []

    def runner():
        try:
            result.append(function(*args))
        except BaseException as error:
            errors.append(error)

    thread = threading.Thread(target=runner, name="h200-download-worker")
    thread.start()
    thread.join()
    if errors:
        raise errors[0]
    return result[0]


def _download_clip_worker(
    host,
    user,
    password,
    cloud_password,
    device_id,
    start_time,
    end_time,
    video_path,
    audio_path,
):
    """Create synchronous Tapo clients before starting the media event loop."""
    hub = Tapo(host, user, password, cloud_password)
    cameras = _paired_cameras(hub)
    if not cameras:
        raise RuntimeError("H200에서 연결된 카메라를 찾지 못했습니다.")
    camera = _pick_camera(cameras, device_id)
    camera_client = Tapo(
        host,
        user,
        password,
        cloud_password,
        childID=camera["device_id"],
    )
    user_id = camera_client.getUserID()
    sample_rate = _audio_sample_rate(camera_client)
    media_sessions = []
    for _ in range(2):
        media_session = camera_client.getMediaSession(StreamType.Download)
        media_session.set_window_size(50)
        media_sessions.append(media_session)
    return _run_coroutine(
        _download_ts,
        media_sessions,
        user_id,
        sample_rate,
        int(start_time),
        int(end_time),
        video_path,
        audio_path,
    )


def download_clip(
    host,
    user,
    password,
    cloud_password,
    device_id,
    start_time,
    end_time,
    video_path,
    audio_path,
):
    result = _run_in_worker(
        _download_clip_worker,
        host,
        user,
        password,
        cloud_password,
        device_id,
        start_time,
        end_time,
        video_path,
        audio_path,
    )
    return json.dumps(result, ensure_ascii=False)
