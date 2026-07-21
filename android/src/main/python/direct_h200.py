import json
import uuid
from datetime import datetime

from pytapo import Tapo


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
                        "filename": "",
                        "downloaded": False,
                        "size": 0,
                        "playUrl": "",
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
