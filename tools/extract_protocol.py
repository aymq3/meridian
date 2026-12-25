#!/usr/bin/env python3
"""Extract the Huawo 6F..8F BLE protocol, the SiFli file-push protocol and the
QuickJS watchface data IDs from jadx-decompiled sources.

    python3 -I extract_protocol.py [--src DIR] [--redecompiled DIR] [--out DIR]

Outputs protocol_spec.json, PROTOCOL_SPEC.md and QJS_API_IDS.md.

How facts get into the output
  parsed    enums, constants, frame literals, record offsets: read from source.
  asserted  layouts built up over several statements are described in this file,
            and each cites source snippets. Every snippet must be found
            (whitespace-insensitively) or the script exits 1 and writes nothing.
  examples  come from the enc_* reference encoders below.

jadx skipped three methods in the main tree (DataManager.receiveDeviceData,
ParseWlDataUtils.parseDataPackets / parseWorkOutData). Facts from those need
--redecompiled, a directory holding DataManager.java and ParseWl.java made with:
    jadx --no-res --show-bad-code --single-class <fqcn> \
         --single-class-output <file> classes6.dex
      com.huawo.sdk.bluetoothsdk.interfaces.task.DataManager
      com.huawo.sdk.bluetoothsdk.wl.ParseWlDataUtils
"""
import argparse
import json
import os
import re
import struct
import sys

SDK = "com/huawo/sdk/bluetoothsdk/"
OPS = SDK + "interfaces/ops/"
MOD = OPS + "models/"
SFC = "com/sifli/siflicore/"
SFW = "com/sifli/watchfacesdk/"
HSF = SDK + "slifi/"
WF = "com/huawo/watchface/"
RE_DM = "@DataManager.java"
RE_WL = "@ParseWl.java"


# --------------------------------------------------------------------------
# Source access
# --------------------------------------------------------------------------
class Sources:
    def __init__(self, src, redecompiled):
        self.src, self.redecompiled = src, redecompiled
        self.text, self.flat, self.errors = {}, {}, []
        self.checked = 0

    def path(self, rel):
        if rel.startswith("@"):
            return os.path.join(self.redecompiled, rel[1:])
        return os.path.join(self.src, rel)

    def read(self, rel):
        if rel not in self.text:
            with open(self.path(rel), encoding="utf-8", errors="replace") as fh:
                self.text[rel] = fh.read()
        return self.text[rel]

    def cite(self, rel, snippet):
        """Return 'file:line' for a snippet, recording an error when absent."""
        self.checked += 1
        try:
            text = self.read(rel)
        except OSError as exc:
            self.errors.append(f"{rel}: {exc}")
            return f"{rel}:?"
        if rel not in self.flat:
            chars, lines, line = [], [], 1
            for ch in text:
                if ch == "\n":
                    line += 1
                elif not ch.isspace():
                    chars.append(ch)
                    lines.append(line)
            self.flat[rel] = ("".join(chars), lines)
        flat, lines = self.flat[rel]
        pos = flat.find(re.sub(r"\s+", "", snippet))
        if pos < 0:
            self.errors.append(f"{rel}: snippet not found: {snippet}")
            return f"{rel}:?"
        return f"{rel}:{lines[pos]}"

    def method(self, rel, signature_regex):
        text = self.read(rel)
        m = re.search(signature_regex + r"[^;{}]*\{", text)
        if not m:
            self.errors.append(f"{rel}: method not found: {signature_regex}")
            return ""
        i, depth = m.end(), 1
        while depth and i < len(text):
            depth += (text[i] == "{") - (text[i] == "}")
            i += 1
        return text[m.start():i]

    # -- constants ---------------------------------------------------------
    def constant(self, rel, dotted):
        """Resolve Class.NAME / Class.Inner.NAME via the imports of `rel`."""
        known = {"Byte.MIN_VALUE": -128, "Byte.MAX_VALUE": 127}
        if dotted in known:
            return known[dotted]
        cls, name = dotted.split(".")[0], dotted.split(".")[-1]
        text = self.read(rel)
        m = re.search(r"^import ([\w.]+\.%s);" % re.escape(cls), text, re.M)
        if m:
            target = m.group(1).replace(".", "/") + ".java"
        else:
            target = os.path.join(os.path.dirname(rel), cls + ".java")
        try:
            body = self.read(target)
        except OSError:
            return None
        m = re.search(r"\b%s\s*=\s*(-?\d+)L?;" % re.escape(name), body)
        if m:
            return int(m.group(1))
        m = re.search(r"^\s*%s\((-?\d+)[,)]" % re.escape(name), body, re.M)
        return int(m.group(1)) if m else None

    def integer(self, rel, expr):
        """Evaluate a literal or constant integer expression, else None."""
        e = expr.strip()
        e = re.sub(r"^\(\s*(byte|int|short)\s*\)\s*", "", e).strip()
        e = re.sub(r"\.getValue\(\)$", "", e)
        if re.fullmatch(r"-?\d+", e):
            return int(e)
        if re.fullmatch(r"[A-Z]\w*(\.\w+)+", e):
            return self.constant(rel, e)
        return None

    def enum(self, rel):
        body = self.read(rel)
        m = re.search(r"\benum \w+[^{]*\{(.*?);", body, re.S)
        out = []
        for name, arg in re.findall(r"(\w+)\(\s*([^,()]+)[^()]*\)", m.group(1)):
            value = self.integer(rel, arg)
            if value is None:
                self.errors.append(f"{rel}: enum {name}: cannot resolve {arg}")
            out.append((name, value))
        return out

    def int_constants(self, rel):
        return [(n, int(v)) for n, v in re.findall(
            r"static final int (\w+) = (-?\d+);", self.read(rel))]


# --------------------------------------------------------------------------
# Generic parsers
# --------------------------------------------------------------------------
def split_args(s):
    out, depth, cur = [], 0, ""
    for ch in s:
        depth += ch in "([{"
        depth -= ch in ")]}"
        if ch == "," and depth == 0:
            out.append(cur.strip())
            cur = ""
        else:
            cur += ch
    return out + [cur.strip()] if cur.strip() else out


def simplify(expr):
    e = re.sub(r"\(byte\)\s*", "", expr)
    e = re.sub(r"\bthis\.", "", e)
    return e


def frame_literals(S, rel):
    """Every {111, ...} byte-array literal and every x[0] = 111 assembly."""
    text, frames = S.read(rel), []
    for m in re.finditer(r"\{\s*111\s*,", text):
        end = text.index("}", m.start())
        items = split_args(text[m.start() + 1:end])
        vals = [S.integer(rel, i) for i in items]
        cells = [f"{v & 0xFF:02X}" if v is not None else f"<{simplify(i)}>"
                 for v, i in zip(vals, items)]
        complete = cells[-1] == "8F"
        declared = None
        if complete and None not in (vals[3], vals[4]):
            declared = (vals[3] & 255) | (vals[4] & 255) << 8
        frames.append({"line": text.count("\n", 0, m.start()) + 1,
                       "kind": "literal" if complete else "header",
                       "bytes": cells, "declared_len": declared,
                       "actual_len": len(cells) - 6 if complete else None})
    for m in re.finditer(r"(\w+)\[\w+\] = 111;", text):
        var, body = m.group(1), text[m.start():m.start() + 1500]
        cells = {}
        for idx, expr in re.findall(
                r"\b%s\[([^\]=]+)\] = ([^;]+);" % re.escape(var), body):
            v = S.integer(rel, expr)
            key = idx.strip()
            if key in cells:
                break
            cells[key] = f"{v & 0xFF:02X}" if v is not None else f"<{simplify(expr)}>"
        frames.append({"line": text.count("\n", 0, m.start()) + 1,
                       "kind": "assembled", "cells": cells})
    return frames


def inventory(S):
    rows = []
    for sub in (OPS, SDK + "wl/task/"):
        for name in sorted(os.listdir(S.path(sub))):
            if not name.endswith(".java"):
                continue
            rel = sub + name
            m = re.search(r"\bclass (\w+)[^{]*?(?:extends (\w+))?[^{]*\{", S.read(rel))
            base = re.search(r"\bclass \w+(?:<[^{]*?>)? extends (\w+)", S.read(rel))
            rows.append({"class": name[:-5], "file": rel,
                         "base": base.group(1) if base else None,
                         "frames": frame_literals(S, rel)})
    return rows


def record_fields(S, rel, ctor):
    """Offsets from `this.x = ... bytesToInt/Long(bArr, a, b)` / `bArr[n]`."""
    body, out = S.method(rel, ctor), []
    for m in re.finditer(r"(?:this\.(\w+)|WorkoutType valueOf) = ([^;]+);", body):
        name, expr = m.group(1) or "type", m.group(2)
        rng = re.search(r"\(bArr, ([\w.]+), ([\w.]+)\)", expr)
        one = re.search(r"\bbArr\[(\d+)\]", expr)
        if rng:
            a, b = (S.integer(rel, x) for x in rng.groups())
        elif one:
            a, b = int(one.group(1)), int(one.group(1)) + 1
        else:
            continue
        note = []
        if "* 1000" in expr:
            note.append("x1000 -> ms")
        if "> 0" in expr:
            note.append("bool: > 0")
        if ".valueOf(" in expr:
            note.append("enum " + re.search(r"(\w+)\.valueOf", expr).group(1))
        guard = re.findall(r"length >= (\d+)", body[:m.start()])
        out.append({"offset": a, "size": b - a, "name": name,
                    "min_payload": int(guard[-1]) if guard else None,
                    "note": ", ".join(note)})
    return out


def workout_v2_fields(S):
    """Track `int iN = iM + k;` in ParseWl.java so offsets are computed."""
    rel, body = RE_WL, S.method(RE_WL, r"parseWorkoutFromBytes\(byte\[\] bArr, int i\b")
    env, out = {"i": 0}, []

    def ev(expr):
        total = 0
        for part in expr.split("+"):
            part = part.strip()
            if part in env:
                total += env[part]
            else:
                v = S.integer(RE_WL, part)
                if v is None:
                    return None
                total += v
        return total

    for stmt in re.findall(r"[^;{}]+;", body):
        s = " ".join(stmt.split())
        m = re.fullmatch(r"(?:int )?(i\d*) = ([\w. +]+);", s)
        if m:
            v = ev(m.group(2))
            if v is not None:
                env[m.group(1)] = v
            continue
        rng = re.search(r"copyOfRange\(bArr, ([\w. +]+), ([\w. +]+)\)", s)
        one = re.search(r"bArr\[(i\d*(?: \+ [\w.]+)?)\] & 255", s)
        if not (rng or one):
            continue
        a = ev(rng.group(1)) if rng else ev(one.group(1))
        b = ev(rng.group(2)) if rng else (a + 1 if a is not None else None)
        if a is None or b is None or b <= a:
            S.errors.append(f"{rel}: workout V2 offset unresolved: {s}")
            continue
        name = re.search(r"workout\.set(\w+)\(", s)
        lhs = re.search(r"(?:long|float)? ?(\w+) = BytesUtils", s)
        label = name.group(1)[0].lower() + name.group(1)[1:] if name else \
            {"f2": "pullTime (-> actualDuration1)", "f": "releaseTime (-> actualDuration2)",
             "bytesToLong": "maxPressure", "bytesToLong2": "minPressure"}.get(
                lhs.group(1) if lhs else "", "(read and discarded)")
        note = ["float32"] if "bytesToFloat" in s else []
        if "* 1000" in s:
            note.append("x1000")
        if "ressure" in label:
            note.append("masked & 0xFFFFFF")
        out.append({"offset": a, "size": b - a, "name": label, "note": ", ".join(note)})
    return out


# --------------------------------------------------------------------------
# Reference encoders (also used for the worked examples)
# --------------------------------------------------------------------------
def u16(v):
    return struct.pack("<H", v & 0xFFFF)


def u32(v):
    return struct.pack("<I", v & 0xFFFFFFFF)


def frame(cmd, typ, payload):
    return bytes([0x6F, cmd, typ]) + u16(len(payload)) + bytes(payload) + b"\x8F"


def tlv(t, data):
    return bytes([t & 0xFF, len(data) & 0xFF]) + bytes(data)


def b8(v):
    return bytes([v & 0xFF])


def crc16(data):
    crc = 0xFFFF
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021 if crc & 0x8000 else crc << 1) & 0xFFFF
    return u16(crc)


def crc32_mpeg2(data):
    crc = 0xFFFFFFFF
    for byte in data:
        crc ^= byte << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7 if crc & 0x80000000 else crc << 1) & 0xFFFFFFFF
    return crc


def utf8_size(b):
    for size, mask, val in ((1, 0x80, 0), (2, 0xE0, 0xC0), (3, 0xF0, 0xE0),
                            (4, 0xF8, 0xF0), (5, 0xFC, 0xF8)):
        if b & mask == val:
            return size
    return 6


def sub_bytes(data, limit):
    """BytesUtils.subBytesOfMaxLength, including its trailing-byte quirk."""
    if len(data) <= limit:
        return data
    pos = last = 0
    while pos < limit:
        last = utf8_size(data[pos])
        pos += last
    return data[:pos - last + 1]


def enc_set_time(year, month, day, hour, minute, second, time_format, tz_seconds):
    a = abs(tz_seconds)
    return frame(0x04, 0x71, u16(year) + bytes(
        [month, day, hour, minute, second, time_format, 0,
         1 if tz_seconds > 0 else 0, a // 3600, a % 3600 // 60]))


def enc_push_message(msg_id, typ, title, content, time_str, phone=None):
    """No truncation: callers must respect the limits in the spec."""
    def part(tag, data):
        return u16(len(data) + 1) + b8(tag) + data
    body = part(1, b8(typ)) + part(2, title.encode())
    if phone and typ in (5, 126):
        body += part(5, phone.encode())
    body += part(3, content.encode()) + part(4, time_str.encode())
    inner = u32(msg_id) + b"\0" + body
    return frame(0x79, 0x71, u16(len(inner)) + inner)


def batches(sizes, limit):
    out, cur, used = [], [], 0
    for i, size in enumerate(sizes):
        if cur and used + size > limit:
            out.append(cur)
            cur, used = [], 0
        cur.append(i)
        used += size
    return out + [cur] if cur else out


def enc_quick_replies(replies):
    """replies: [(id, text)] -> list of frames, each ACKed before the next."""
    if not replies:
        return [frame(0xDB, 0x71, b"\x03\x03\x00")]
    def to_bytes(rid, text):
        raw = text.encode()
        if len(raw) > 100:
            raw = sub_bytes(raw, 100)
            text = raw.decode("utf-8", "replace")
        return b8(rid) + crc16(text.encode()) + raw, text

    # The SDK calls QuickReply.toBytes() twice (sizing, then building) and the
    # first call replaces the text, so an over-long text is cut twice.
    items, sizes = [], []
    for idx, (rid, text) in enumerate(replies):
        data, text = to_bytes(rid, text)
        sizes.append(len(data) + 3)
        data, text = to_bytes(rid, text)
        items.append(b"\x01" + b8(len(data) + 1) + b8(idx) + data)
    return [frame(0xDB, 0x71, b"\x03\x00\x01" + b8(len(replies))
                  + b"".join(items[i] for i in grp))
            for grp in batches(sizes, 247)]


def contact_bytes(name, number, rgb=None):
    out = tlv(2, sub_bytes(name.encode(), 60))
    if rgb:
        out += tlv(4, bytes(rgb))
    return out + tlv(3, sub_bytes(number.encode(), 24))


def enc_contacts(contacts, chunk=20):
    """chunk = BluetoothSDK.getMTU() = negotiated ATT MTU - 3 (default 20)."""
    if not contacts:
        return [frame(0x06, 0x71, b"\x00\x01\x00")]
    items = [b"\x01\x01" + b8(i + 1) + contact_bytes(*c) for i, c in enumerate(contacts)]
    limit = min(chunk, 247) - 9
    if any(len(i) > limit for i in items):
        raise ValueError("contact larger than one batch: the SDK loops forever here")
    return [frame(0x06, 0x71, b"\x00\x01" + b8(len(contacts))
                  + b"".join(items[i] for i in grp))
            for grp in batches([len(i) for i in items], limit)]


def enc_music_info(state, name, volume, duration, position):
    """state: None, 0 = playing, 1 = pause."""
    if state is None:
        return frame(0xD0, 0x80, b"\x03" + tlv(0xFF, b""))
    out = tlv(0, b8(state))
    if name is not None:
        out += tlv(1, name.encode()[:252])
    return frame(0xD0, 0x80, b"\x03" + out + tlv(2, b8(volume))
                 + tlv(3, u32(duration)) + tlv(4, u32(position)))


def enc_music_state(state, name=None):
    if state is None:
        return frame(0xD0, 0x80, b"\xFF")
    return frame(0xD0, 0x80, b8(state) + (name or "").encode())


def enc_alarms(alarms):
    """alarms: dicts(content, week, date, times, repeat, on, snooze)."""
    if not alarms:
        return [frame(0x9C, 0x71, b"\x05")]
    out = []
    for idx, a in enumerate(alarms, 1):
        t = tlv(0, b"\x04")
        if a.get("content"):
            t += tlv(1, a["content"].encode())
        if a.get("week", 0) > 0:
            t += tlv(2, b8(a["week"]))
        if a.get("date"):
            y, m, d = a["date"]
            t += tlv(3, u16(y) + bytes([m, d]))
        for hh, mm in a.get("times", []):
            t += tlv(4, bytes([hh, mm]))
        t += tlv(5, bytes(a.get("repeat", (0, 0)))) + tlv(6, b8(1 if a.get("on") else 0))
        t += tlv(7, b"\x07") + tlv(8, b8(a.get("snooze", 0)))
        out.append(frame(0x9C, 0x71, b"\x06" + b8((len(alarms) << 4 & 0xF0) | (idx & 15)) + t))
    return out


def enc_weather(city, typ, cur, tmin, tmax, humidity, feels, uv, visibility,
                pressure, wind, forecast=()):
    t = tlv(2, city.encode()) + tlv(3, b8(typ)) + tlv(4, b8(cur)) + tlv(8, b8(tmin))
    t += tlv(9, b8(tmax)) + tlv(5, b8(humidity)) + tlv(10, b8(feels)) + tlv(11, b8(uv))
    t += tlv(17, u32(visibility)) + tlv(12, u32(pressure)) + tlv(31, b8(wind))
    for day, (ft, lo, hi) in enumerate(forecast, 1):
        t += tlv(29, b8(day) + u16(ft) + b8(lo) + b8(hi))
    return frame(0x78, 0x71, t)


def enc_sedentary(on, week, interval_s, start, end):
    return frame(0x5E, 0x71, b8(week + (128 if on else 0)) + b8(interval_s // 60)
                 + bytes([*start, *end, 1, 0]))


def enc_drink(on, start, end, interval, duration, week):
    return frame(0x9D, 0x71, b"\0" + b8(1 if on else 0) + tlv(0, bytes(start))
                 + tlv(1, bytes(end)) + tlv(2, u16(interval)) + tlv(3, u16(duration))
                 + tlv(4, b8(week)))


def enc_feature_switches(bits):
    return frame(0x90, 0x71, b"\0" + u32(sum(1 << b for b in bits)))


def enc_delete_watchface(name):
    raw = name.encode()
    return frame(0x11, 0x71, b"\x01\x00" + b8(len(raw)) + raw)


def sifli_msg(cmd, body=b""):
    return u16(cmd) + u16(len(body)) + body


def sifli_pack(message, mtu=247, cate=4):
    """SFSerialTransportPack.parsePackets + marshal -> list of GATT writes."""
    mtu = min(mtu, 247)
    if len(message) < mtu - 7:
        parts = [message]
    else:
        rest = message[mtu - 7:]
        parts = [message[:mtu - 7]] + [rest[i:i + mtu - 5]
                                       for i in range(0, len(rest), mtu - 5)]
    if len(parts) == 1:
        return [bytes([cate, 0]) + u16(len(message)) + parts[0]]
    out = [bytes([cate, 1]) + u16(len(message)) + parts[0]]
    for i, p in enumerate(parts[1:], 1):
        out.append(bytes([cate, 3 if i == len(parts) - 1 else 2]) + p)
    return out


def sifli_file_trailer(data, pad):
    padding = bytes([pad]) * (-len(data) % 4)
    return padding + u32(crc32_mpeg2(data + padding))


def spp_pack(data, cate=4):
    return u32(1397048134) + u32(len(data)) + bytes([cate, 0, 0, 0]) + data \
        + u32(crc32_mpeg2(data))


# --------------------------------------------------------------------------
# Command descriptions. Request offsets are absolute frame offsets, response
# offsets are payload offsets (frame offset - 5).
# --------------------------------------------------------------------------
ACK = "ACK"
VOID = "none"


def command_specs():
    H = "8001 write / 8002 notify"
    V = "8003 write"
    time_dump = OPS + "SetDeviceTime.java"
    return [
        ("Device information and time", [
            dict(name="GetBattery", file="GetBattery.java", ch=H,
                 template="6F 08 70 01 00 00 8F",
                 response=[(0, 1, "i8", "battery", "percent; read as a signed Java byte")],
                 cite=[("this.value = businessBytes[0];")]),
            dict(name="GetBatteryAndState", file="GetBatteryAndState.java", ch=H,
                 template="6F 08 70 01 00 01 8F",
                 response=[(0, 1, "u8", "charging", "1 = charging, anything else = not charging"),
                           (1, 1, "u8", "battery", "percent"),
                           (2, 1, "u8", "savingMode", "1 = power saving; only if payload >= 3 bytes")],
                 cite=["if (businessBytes[0] == 1) {", "this.value = businessBytes[1] & 255;",
                       "this.savingMode = businessBytes[2] == 1;"]),
            dict(name="GetFirmwareVersion", file="GetFirmwareVersion.java", ch=H,
                 template="6F 03 70 01 00 07 8F",
                 response=[(0, 1, "u8", "(skipped)", "not read by the SDK"),
                           ("1..", "N-1", "chars", "version", "each byte appended as one char")],
                 cite=["for (int i = 1; i < businessBytes.length; i++)",
                       "sb.append((char) businessBytes[i]);"]),
            dict(name="GetDeviceInfo", file="GetDeviceInfo.java", ch=H,
                 template="6F 03 70 01 00 08 8F",
                 response=[(0, 1, "u8", "(skipped)", "not read by the SDK"),
                           ("1..", "N-1", "TLV list", "info", "type u8, len u8, data")],
                 tlvs=[("0x01", "V part of the version", "bytes printed as signed decimals joined by '.'"),
                       ("0x02", "R part", "same"), ("0x03", "T part", "same"),
                       ("0x04", "H part", "same"),
                       ("0x05", "B part", "first byte as %02d; empty data -> parse error"),
                       ("0x0F", "device id", "UTF-8; empty data -> parse error"),
                       ("0x10", "device type", "UTF-8"),
                       ("0x13", "protocolVersion", "uint LE"),
                       ("0x14", "watchfaceVersion", "uint LE"),
                       ("0x15", "feature bitmap", "raw bytes; if >= 16 bytes, data[9] & 0x20 = recordFromDevice"),
                       ("0x16", "MAC", "bytes printed as hex joined by ':'"),
                       ("0x17", "bindState", "uint LE"), ("0x18", "language", "uint LE -> Language enum"),
                       ("0x19", "supported languages", "one Language byte each"),
                       ("0x1A", "displayed watchface id", "UTF-8"),
                       ("0x1B", "battery", "uint LE"), ("0x1C", "(ignored)", ""),
                       ("0x1D", "map authorisation", "if > 1 byte: [0] > 0 = authorised, [1..] = map UUID as hex")],
                 notes=["Version string = V{01}R{02}T{03}H{04}B{05}, set only once all five are present.",
                        "SDK quirk: it copies `length - 2` bytes into a `length - 1` buffer, so the last "
                        "payload byte is replaced by 0x00 before TLV parsing. Your own parser should read all bytes."],
                 cite=["System.arraycopy(businessBytes, 1, bArr2, 0, length - 2);",
                       'String.format(Locale.ENGLISH, "%02d", Byte.valueOf(valueUnit.getData()[0]))',
                       "(valueUnit.getData()[9] & 32) > 0",
                       "this.deviceInfo.setMapAuthorized(valueUnit.getData()[0] > 0);",
                       '+ str + "R" + str2 + "T" + str3 + "H" + str4 + "B" + str5']),
            dict(name="SetDeviceTime", file="SetDeviceTime.java", ch=H,
                 template="6F 04 71 0C 00 <yearLo> <yearHi> <month> <day> <hour> <min> <sec> "
                          "<timeFormat> 00 <tzSign> <tzHours> <tzMinutes> 8F",
                 request=[(5, 2, "u16", "year", ""), (7, 1, "u8", "month", "1-12"),
                          (8, 1, "u8", "day", "1-31"), (9, 1, "u8", "hour", "0-23"),
                          (10, 1, "u8", "minute", ""), (11, 1, "u8", "second", ""),
                          (12, 1, "u8", "timeFormat", "constructor arg: -1 -> 1 if Android uses 24 h else 2; "
                                                     "0 -> 0; 1 -> 1; other -> 2. TimeFormat enum: 1 = 24 h, 2 = 12 h"),
                          (13, 1, "u8", "constant", "00"),
                          (14, 1, "u8", "tzSign", "1 if UTC offset > 0, otherwise 0 (also 0 for UTC)"),
                          (15, 1, "u8", "tzHours", "|offset| / 3600"),
                          (16, 1, "u8", "tzMinutes", "|offset| % 3600 / 60")],
                 response=ACK,
                 notes=["Fields are local time. The offset is TimeZone.getOffset(date), so it includes DST.",
                        "jadx left this method as a register dump; offsets are read from that dump."],
                 examples=[("2026-12-25 13:45:30, 24 h, UTC+05:30",
                            lambda: enc_set_time(2026, 12, 25, 13, 45, 30, 1, 19800))],
                 cite=[(time_dump, s) for s in (
                     "r3 = 3 int r1 = r1.get(r12)".replace("r3 = 3 ", ""),
                     "int r5 = r1.get(r4) int r5 = r5 + r2",
                     "r6 = 18 byte[] r6 = new byte[r6]", "r16 = 3 r6[r16] = r10 r6[r20] = r15 r6[r18] = r14",
                     "r14 = 6 r6[r14] = r3", "r3 = 7 r6[r3] = r5", "r3 = 8 r6[r3] = r7",
                     "r3 = 9 r6[r3] = r9", "r3 = 10 r6[r3] = r11 r6[r8] = r1 r6[r10] = r4 r6[r17] = r15",
                     "r1 = 14 r6[r1] = r12 r1 = 15 r6[r1] = r13 r1 = 16 r6[r1] = r2",
                     "int r2 = r14.getOffset(r12) int r2 = r2 / 1000 if (r2 <= 0) goto L62",
                     "int r13 = r2 / 3600 int r2 = r2 % 3600 int r2 = r2 / 60")]),
        ]),
        ("Notifications, replies and media", [
            dict(name="PushMessage", file="PushMessage.java", ch=H,
                 layout="6F 79 71 | N u16 | innerLen u16 | id u32 | 00 | message TLVs | 8F",
                 request=[(3, 2, "u16", "N", "payload length = innerLen + 2"),
                          (5, 2, "u16", "innerLen", "bytes from offset 7 up to the trailer"),
                          (7, 4, "u32", "id", "SocialMessage.getId()"),
                          (11, 1, "u8", "constant", "00"),
                          ("12..", "var", "message TLVs", "fields", "len u16 LE (= data length + 1), tag u8, data")],
                 tlvs=[("1 (first)", "type", "len = 2, one SocialType byte"),
                       ("2", "title", "UTF-8"),
                       ("5", "phone", "UTF-8; only for IncomingCall (5) or NEW_INCOMINGCALL (126) with a non-empty phone"),
                       ("3", "content", "UTF-8"),
                       ("4 (last)", "time", "15 ASCII chars yyyyMMdd'T'HHmmss, local time")],
                 response=ACK,
                 notes=["The message TLV has its length first and tag second, unlike the usual type/len TLV.",
                        "Order on the wire is 1, 2, [5], 3, 4.",
                        "Default limits: title 90 bytes, content 357 bytes (cut on a character boundary, '...' appended "
                        "within the budget). With maxLength set, content budget = maxLength - (titleLen + 3).",
                        "The cmdTotalLenLimit variant instead shrinks content, then title, until the whole frame fits "
                        "maxLength (minimum 8); there the phone is limited to 64 bytes.",
                        "Hanging up a call is the same frame with type OffCall (6)."],
                 examples=[("id 1, WhatsApp (10), title 'Al', content 'Hi', 2026-12-25 13:45:30",
                            lambda: enc_push_message(1, 10, "Al", "Hi", "20261225T134530"))],
                 cite=["bArr6[0] = intToBytes6[0]; bArr6[1] = intToBytes6[1]; System.arraycopy(intToBytes7, 0, bArr6, 2, 4); bArr6[6] = 0;",
                       "byte[] bArr2 = {intToBytes[0], intToBytes[1], 1, (byte) this.message.getType()};",
                       "bytes2 = BytesUtils.subBytesOfMaxLength(bytes2, 90);", "i3 == -1 ? 357 : i3 - i2",
                       "bArr4[2] = 2;", "bArr5[2] = 3;", "bArr3[2] = 4;", "bArr[2] = 5;",
                       "new byte[]{111, 121, 113, intToBytes8[0], intToBytes8[1]}",
                       "System.arraycopy(bArr5, 0, bArr6, i7, i4);", "System.arraycopy(bArr3, 0, bArr6, i7 + i4, i);"]),
            dict(name="SetQuickReplies", file="SetQuickReplies.java", ch=H,
                 layout="6F DB 71 | N u16 | 03 00 01 | totalCount u8 | items | 8F",
                 request=[(3, 2, "u16", "N", "items length + 4"), (5, 3, "bytes", "constant", "03 00 01"),
                          (8, 1, "u8", "totalCount", "all replies, not just this batch"),
                          ("9..", "var", "items", "items", "see below")],
                 tlvs=[("item +0", "01", "constant"), ("item +1", "len u8", "text bytes + 4"),
                       ("item +2", "index u8", "0-based position in the whole list"),
                       ("item +3", "id u8", "QuickReply.id"),
                       ("item +4", "crc16 u16 LE", "CRC-16/CCITT-FALSE of the UTF-8 text"),
                       ("item +6", "text", "UTF-8, limited to 100 bytes")],
                 response=ACK,
                 notes=["Items are batched so that the item bytes of one frame total at most 247; every frame is ACKed before the next.",
                        "SDK quirk: when cutting at 100 bytes leaves a stray lead byte, the CRC covers the text decoded again "
                        "(the stray byte counts as EF BF BD), not the bytes sent. Cut on a character boundary to avoid this.",
                        "Empty list (also DelAllQuickReplies): 6F DB 71 03 00 03 03 00 8F.",
                        "An empty text makes the SDK's crc16() return null and crash; do not send one."],
                 examples=[("one reply, id 1, 'OK'", lambda: enc_quick_replies([(1, "OK")])[0])],
                 cite=["bArr[0] = 1; bArr[1] = (byte) (bytes.length + 1); bArr[2] = (byte) intValue;",
                       "BytesUtils.intToBytes(i5 + 4, 2)", "if (length > 247) {",
                       "bArr2[5] = 3; bArr2[6] = 0; bArr2[7] = 1; bArr2[8] = (byte) this.quickReplyList.size();",
                       "new byte[]{111, -37, 113, 3, 0, 3, 3, 0, -113}",
                       (MOD + "QuickReply.java", "bArr[0] = (byte) this.id; bArr[1] = crc16[0]; bArr[2] = crc16[1];"),
                       (MOD + "QuickReply.java", "BytesUtils.subBytesOfMaxLength(bytes, 100)")]),
            dict(name="SetDeviceMusicInfo", file="SetDeviceMusicInfo.java", ch=V,
                 layout="6F D0 80 | N u16 | 03 | TLVs | 8F",
                 request=[(3, 2, "u16", "N", "TLV length + 1"), (5, 1, "u8", "constant", "03"),
                          ("6..", "var", "TLV list", "fields", "type u8, len u8, data")],
                 tlvs=[("00", "state u8", "0 = playing, 1 = paused"),
                       ("01", "name", "UTF-8, hard cut at 252 bytes; omitted when null"),
                       ("02", "volume u8", ""), ("03", "duration u32 LE", "unit not stated in the SDK"),
                       ("04", "position u32 LE", "unit not stated in the SDK"),
                       ("FF", "no player", "len 0; sent alone when state is None")],
                 response=VOID,
                 examples=[("playing 'Song', volume 50, duration 180, position 10",
                            lambda: enc_music_info(0, "Song", 50, 180, 10)),
                           ("no player", lambda: enc_music_info(None, None, 0, 0, 0))],
                 cite=["byte[] bArr = {111, -48, Byte.MIN_VALUE};", "new ValueUnit(255, 0, new byte[0])",
                       "arrayList.add(new ValueUnit(0, 1, 0));", "Math.min(252, bytes.length)",
                       "new ValueUnit(3, 4, BytesUtils.longToBytes(this.musicInfo.getDuration(), 4))",
                       "new ValueUnit(4, 4, BytesUtils.longToBytes(this.musicInfo.getPosition(), 4))",
                       "bArr4[intToBytes.length + 3] = 3;"]),
            dict(name="SetMusicState", file="SetMusicState.java", ch=V,
                 layout="6F D0 80 | N u16 | state u8 | name | 8F",
                 request=[(3, 2, "u16", "N", "name length + 1"), (5, 1, "u8", "state", "0 = playing, 1 = otherwise"),
                          ("6..", "N-1", "UTF-8", "name", "no length limit applied")],
                 response=VOID,
                 notes=["State None: 6F D0 80 01 00 FF 8F.",
                        "SetMusicVolumn uses the same command: 6F D0 80 02 00 02 <volume> 8F."],
                 examples=[("playing 'Song'", lambda: enc_music_state(0, "Song"))],
                 cite=["new byte[]{111, -48, Byte.MIN_VALUE, 1, 0, -1, -113}",
                       "this.state == MusicState.Playing ? (byte) 0 : (byte) 1",
                       "bArr2[5] = b; System.arraycopy(bArr, 0, bArr2, 6, bArr.length);",
                       (OPS + "SetMusicVolumn.java", "new byte[]{111, -48, Byte.MIN_VALUE, 2, 0, 2, (byte) this.volumn, -113}")]),
        ]),
        ("Device control", [
            dict(name="ControlDevice", file="ControlDevice.java", ch=H,
                 template="6F 1A 71 01 00 <control> 8F",
                 request=[(5, 1, "u8", "control", "Control enum, see section 8")], response=ACK,
                 notes=["Find Watch: start 6F 1A 71 01 00 22 8F, stop 6F 1A 71 01 00 36 8F.",
                        "Find Phone starts on the watch (event D2, section 6). The phone answers PhoneFound: 6F 1A 71 01 00 10 8F.",
                        "Camera: enter 6F 1A 71 01 00 0B 8F, exit 6F 1A 71 01 00 0C 8F. The shutter press comes from the "
                        "watch (event D1, section 6).",
                        "SetPhotographState (8003, no reply): 6F 1A 81 02 00 D1 01 8F. Its state argument is ignored."],
                 cite=["new byte[]{111, 26, 113, 1, 0, (byte) this.cmd.getValue(), -113}"]),
        ]),
        ("Switches, monitoring and reminders", [
            dict(name="GetFeatureSwitches", file="GetFeatureSwitches.java", ch=H,
                 template="6F 90 70 01 00 00 8F",
                 response=[("0..", "N", "uint LE", "mask", "bit n = FeatureSwitchType n; the SDK reads bits 0-29")],
                 notes=["The reply mask starts at payload byte 0, but the Set request has a leading 00 before its mask."],
                 cite=["j |= (businessBytes[i] & 255) << (i * 8);", "for (int i2 = 0; i2 < 30; i2++)"]),
            dict(name="SetFeatureSwitches", file="SetFeatureSwitches.java", ch=H,
                 template="6F 90 71 05 00 00 <mask0> <mask1> <mask2> <mask3> 8F",
                 request=[(5, 1, "u8", "constant", "00"), (6, 4, "u32", "mask", "all switches at once; bits left out are sent as off")],
                 response=ACK,
                 examples=[("CallsRemind, MessageRemind and HRMonitor on", lambda: enc_feature_switches([4, 6, 18]))],
                 cite=["j |= 1 << featureSwitch.getType().getValue();"]),
            dict(name="SetHeartrateMonitorInterval", file="SetHeartrateMonitorInterval.java", ch=H,
                 template="6F 5C 71 01 00 <interval> 8F",
                 request=[(5, 1, "u8", "interval", "unit not stated in the SDK")], response=ACK, cite=[]),
            dict(name="SetSpO2MonitorInterval", file="SetSpO2MonitorInterval.java", ch=H,
                 template="6F 63 71 03 00 01 01 <interval> 8F",
                 request=[(5, 2, "bytes", "TLV header", "type 01, len 01"),
                          (7, 1, "u8", "interval", "unit not stated in the SDK")], response=ACK,
                 notes=["Turning SpO2 monitoring on or off is a separate feature switch (bit 29)."], cite=[]),
            dict(name="SetStressMonitorInterval", file="SetStressMonitorInterval.java", ch=H,
                 template="6F 63 71 03 00 02 01 <interval> 8F",
                 request=[(5, 2, "bytes", "TLV header", "type 02, len 01"),
                          (7, 1, "u8", "interval", "unit not stated in the SDK")], response=ACK,
                 notes=["setStressMonitorEnable toggles switch bit 21 (FatigueMonitor), not bit 26 (StressMonitor)."],
                 cite=[(SDK + "BluetoothSDK.java", "new SetFeatureSwitch(boolCallback, new FeatureSwitch(FeatureSwitchType.FatigueMonitor, z))")]),
            dict(name="SetAutoDetectWorkoutsSwitch", file="SetAutoDetectWorkoutsSwitch.java", ch=H,
                 template="6F 63 71 03 00 15 01 <enabled> 8F",
                 request=[(5, 2, "bytes", "TLV header", "type 15 hex, len 01"),
                          (7, 1, "u8", "enabled", "1 on, 0 off")], response=ACK, cite=[]),
            dict(name="SetSedentaryReminder", file="SetSedentaryReminder.java", ch=H,
                 template="6F 5E 71 08 00 <week> <interval> <startHour> <startMin> <endHour> <endMin> 01 00 8F",
                 request=[(5, 1, "u8", "week and on flag", "WeekDay bits 0-6 (Mon = bit 0 .. Sun = bit 6); bit 7 = on"),
                          (6, 1, "u8", "interval / 60", "the model holds 60x this value"),
                          (7, 1, "u8", "startHour", ""), (8, 1, "u8", "startMinute", ""),
                          (9, 1, "u8", "endHour", ""), (10, 1, "u8", "endMinute", ""),
                          (11, 2, "bytes", "constant", "01 00")], response=ACK,
                 examples=[("on, Mon-Fri, interval 3600, 09:00-18:00",
                            lambda: enc_sedentary(True, 31, 3600, (9, 0), (18, 0)))],
                 cite=["week += Error.DFU_ERROR_WRITE_CCCD_TIMEOUT;",
                       (MOD + "SedentaryReminder.java", "this.interval = (bArr[1] & 255) * 60;")]),
            dict(name="SetDrinkWaterReminder", file="SetDrinkWaterReminder.java", ch=H,
                 layout="6F 9D 71 | 15 00 | 00 | on | 00 02 sh sm | 01 02 eh em | 02 02 interval u16 | 03 02 duration u16 | 04 01 week | 8F",
                 request=[(5, 1, "u8", "constant", "00"), (6, 1, "u8", "on", "1 or 0"),
                          (7, 4, "TLV 00", "start", "00 02 hour minute"), (11, 4, "TLV 01", "end", "01 02 hour minute"),
                          (15, 4, "TLV 02", "interval", "02 02 u16 LE; unit not stated"),
                          (19, 4, "TLV 03", "duration", "03 02 u16 LE; unit not stated"),
                          (23, 3, "TLV 04", "week", "04 01 week bits"), (26, 1, "u8", "trailer", "8F")],
                 response=ACK,
                 examples=[("on, 09:00-21:00, interval 60, duration 10, every day",
                            lambda: enc_drink(True, (9, 0), (21, 0), 60, 10, 127))],
                 cite=["bArr[3] = 21; bArr[4] = 0; bArr[5] = 0; bArr[6] = this.dwr.isOn() ? (byte) 1 : (byte) 0;",
                       "new ValueUnit(2, 2, this.dwr.getInterval())", "new ValueUnit(3, 2, this.dwr.getDuration())",
                       "new ValueUnit(4, 1, this.dwr.getWeek())"]),
        ]),
        ("Alarms, weather and contacts", [
            dict(name="SetAlarms", file="SetAlarms.java", ch=H,
                 layout="6F 9C 71 | N u16 | 06 | count<<4 or id | TLVs | 8F  (one frame per alarm)",
                 request=[(3, 2, "u16", "N", "TLV length + 2"), (5, 1, "u8", "constant", "06"),
                          (6, 1, "u8", "count / id", "high nibble = number of alarms, low nibble = 1-based id"),
                          ("7..", "var", "TLV list", "fields", "type u8, len u8, data")],
                 tlvs=[("00 01", "04", "ReminderType.WakeUp, constant"), ("01 len", "content", "UTF-8; omitted when empty"),
                       ("02 01", "week", "bits; omitted when 0"),
                       ("03 04", "date", "year u16 LE, month, day; only if all are > 0"),
                       ("04 02", "time", "hour, minute; repeated for each time point"),
                       ("05 02", "repeat", "RepeatPeriodUnit, value"), ("06 01", "on", "1 or 0"),
                       ("07 01", "07", "constant"), ("08 01", "snooze", "unit not stated")],
                 response=ACK,
                 notes=["Each alarm frame is ACKed before the next one goes out.",
                        "Empty list -> DeleteAllAlarms: 6F 9C 71 01 00 05 8F.",
                        "The count and id nibbles hold at most 15; the SDK does not check this."],
                 examples=[("one alarm, 07:30 Mon-Fri, on",
                            lambda: enc_alarms([dict(week=31, times=[(7, 30)], on=True)])[0])],
                 cite=["(byte) ((this.alarmList.size() << 4) & 240)", "bArr4[5] = (byte) 6; bArr4[6] = (byte) ((alarm.getId() & 15) | size);",
                       "new ValueUnit(i3, 1, ReminderType.WakeUp.getValue())", "arrayList2.add(new ValueUnit(7, 1, 7));",
                       "new ValueUnit(8, 1, alarm.getSnooze())", "bArr4[1] = -100;",
                       (OPS + "DeleteAllAlarms.java", "new byte[]{111, -100, 113, 1, 0, 5, -113}")]),
            dict(name="SetWeather", file="SetWeather.java", ch=H,
                 layout="6F 78 71 | N u16 | TLVs | 8F",
                 request=[(3, 2, "u16", "N", "TLV length"), ("5..", "var", "TLV list", "fields", "in the order below")],
                 tlvs=[("02 len", "city", "UTF-8"), ("03 01", "weather type", "values are not enumerated in the SDK"),
                       ("04 01", "current temperature", "signed byte"), ("08 01", "minimum temperature", "signed byte"),
                       ("09 01", "maximum temperature", "signed byte"), ("05 01", "humidity", ""),
                       ("0A 01", "feels-like temperature", "signed byte"), ("0B 01", "UV index", ""),
                       ("11 04", "visibility", "u32 LE, unit not stated"), ("0C 04", "pressure", "u32 LE, unit not stated"),
                       ("1F 01", "wind scale", ""),
                       ("1D 05", "forecast day (repeated)", "day index from 1, type u16 LE, min, max")],
                 response=ACK,
                 examples=[("'Pune', type 1, 25C (18..31), 40%, feels 26, UV 5, vis 10, 1013, wind 2; one forecast day",
                            lambda: enc_weather("Pune", 1, 25, 18, 31, 40, 26, 5, 10, 1013, 2, [(1, 17, 30)]))],
                 cite=["new ValueUnit(2, this.city)", "new ValueUnit(17, 4, this.today.getVisibility())",
                       "new ValueUnit(12, 4, this.today.getPressure())", "new ValueUnit(31, 1, (int) this.today.getWindScale())",
                       "arrayList.add(valueUnit3); arrayList.add(valueUnit5); arrayList.add(valueUnit6); arrayList.add(valueUnit4);",
                       "new ValueUnit(29, 5, new byte[]{(byte) i, intToBytes[0], intToBytes[1], (byte) weather.getMinimumTemperature(), (byte) weather.getMaximumTemperature()})",
                       "new byte[]{111, 120, 113, intToBytes2[0], intToBytes2[1]}"]),
            dict(name="SetContacts", file="SetContacts.java", ch=H,
                 layout="6F 06 71 | N u16 | 00 01 | totalCount u8 | items | 8F",
                 request=[(3, 2, "u16", "N", "items length + 3"), (5, 2, "bytes", "constant", "00 01 (TLV 00, len 1)"),
                          (7, 1, "u8", "totalCount", "all contacts, not just this batch"),
                          ("8..", "var", "items", "items", "TLVs below, per contact")],
                 tlvs=[("01 01", "index", "1-based"), ("02 len", "name", "UTF-8, limited to 60 bytes"),
                       ("04 03", "colour R G B", "optional, only when a colour is set"),
                       ("03 len", "number", "UTF-8, limited to 24 bytes")],
                 response=ACK,
                 notes=["Item bytes per frame are limited to min(chunk, 247) - 9, where chunk = ATT MTU - 3. Each frame is ACKed.",
                        "If one contact exceeds that limit the SDK's batching loop never ends, so negotiate the MTU first.",
                        "Empty list: 6F 06 71 03 00 00 01 00 8F.",
                        "SetContacts2 is a second variant: header 06 04 <count u32 LE> (N = items + 6), items begin "
                        "05 04 <index u32 LE>, limit min(chunk, 247) - 12."],
                 examples=[("one contact, 'Al' / '123'", lambda: enc_contacts([("Al", "123")], 244)[0])],
                 cite=["Math.min(BluetoothSDK.getMTU(), 247) - 9", "bArr[0] = 1; bArr[1] = 1; intValue++; bArr[2] = (byte) intValue;",
                       "bArr2[5] = 0; bArr2[6] = 1; bArr2[7] = (byte) this.contactList.size();",
                       (MOD + "Contact.java", "BytesUtils.subBytesOfMaxLength(str.getBytes(charset), 60)"),
                       (MOD + "Contact.java", "BytesUtils.subBytesOfMaxLength(this.number.getBytes(charset), 24)"),
                       (MOD + "Contact.java", "bArr2[i] = 4; bArr2[length + 3] = (byte) 3;"),
                       (OPS + "SetContacts2.java", "bArr2[5] = 6; bArr2[6] = 4;")]),
        ]),
        ("Watchfaces", [
            dict(name="GetWatchfaceNameList", file="GetWatchfaceNameList.java", ch=H,
                 template="6F 11 70 01 00 00 8F",
                 response=[("0..", "N", "TLV list", "names", "each type 00 = one name")],
                 notes=["The SDK drops the last data byte of every name (treated as a terminator), then decodes UTF-8."],
                 cite=["byte[] bArr2 = new byte[data.length - 1];"]),
            dict(name="SwitchWatchface", file="SwitchWatchface.java", ch=H,
                 template="6F 42 71 05 00 01 <id0> <id1> <id2> <id3> 8F",
                 request=[(5, 1, "u8", "constant", "01 (DeleteWatchface by id uses 02)"),
                          (6, 4, "u32", "id", "watchface id")], response=ACK,
                 notes=["No method in BluetoothSDK.java creates this class. BluetoothSDK.switchWatchfaceBy(int) sends "
                        "SetFaceScreen (command 05) with the backgroundStyle field instead.",
                        "Switching by name is SetWatchfaceName: 6F 11 71 | N u16 | 00 | 00 len name | 8F."],
                 cite=[(OPS + "DeleteWatchface.java", "new byte[]{111, 66, 113, 5, 0, 2,"),
                       (SDK + "BluetoothSDK.java", "switchWatchfaceBy(")]),
            dict(name="DeleteWatchfaceByName", file="DeleteWatchfaceByName.java", ch=H,
                 layout="6F 11 71 | N u16 | 01 | 00 | nameLen u8 | name | 8F",
                 request=[(3, 2, "u16", "N", "nameLen + 3"), (5, 1, "u8", "constant", "01 = delete"),
                          (6, 1, "u8", "TLV type", "00"), (7, 1, "u8", "nameLen", ""),
                          ("8..", "nameLen", "UTF-8", "name", "no terminator is added")], response=ACK,
                 examples=[("'JW_A'", lambda: enc_delete_watchface("JW_A"))],
                 cite=["bArr[0] = 0; bArr[1] = (byte) bytes.length;", "BytesUtils.intToBytes(length + 3, 2)",
                       "bArr2[1] = 17; bArr2[2] = 113;", "bArr2[5] = 1; System.arraycopy(bArr, 0, bArr2, 6, i);"]),
        ]),
    ]


BASE_CITES = [
    ("Get tasks reassemble notifications until length = N + 6", OPS + "base/GetTask.java", "if (bArr6.length != bytesToInt + 6)"),
    ("Length is the u16 LE at offsets 3-4", OPS + "base/GetTask.java", "BytesUtils.bytesToInt(bArr5, 3, 5)"),
    ("A reply must echo the command byte", OPS + "base/GetTask.java", "if (bArr5[1] != sendBytes[1])"),
    ("Payload = bytes 5 .. length-2", OPS + "base/GetTask.java", "System.arraycopy(this.recvBytes, 5, bArr, 0, r0.length - 6);"),
    ("Command BF: record count at frame offsets 10-11", OPS + "base/GetTask.java", "this.count = BytesUtils.bytesToInt(this.recvBytes, 10, 12);"),
    ("ACK is exactly 8 bytes", OPS + "base/SetTask.java", "if (bArr.length != 8)"),
    ("ACK byte 5 = request command", OPS + "base/SetTask.java", "if (bArr[5] != sendBytes[1])"),
    ("ACK byte 6 = status, 0 = success", OPS + "base/SetTask.java", "byte b = bArr[6]; this.result = b == 0;"),
    ("Record tasks collect `count` separate frames", OPS + "base/MultiGetTask.java", "this.recvBytesList.size() == this.count ? DataParseState.DONE : DataParseState.UNDONE"),
    ("Events need 6F, 8F and an exact length", SDK + "interfaces/task/DataParser.java", "if (bArr[0] == 111 && bArr[bArr.length - 1] == -113 && bArr.length >= 5)"),
    ("Integers are little-endian", SDK + "interfaces/utils/BytesUtils.java", "bArr[i3] = (byte) ((i >> (i3 * 8)) & 255);"),
    ("Default write chunk is 20 bytes", SDK + "core/BleManager.java", "private int splitWriteNum = 20;"),
    ("TLV = type u8, len u8, data", MOD + "inners/ValueUnit.java", "bArr[i2 + 1] = (byte) valueUnit.getLength();"),
]

LEGACY_SYNC = [
    ("GetActivityNum", "6F 52 70 01 00 00 8F", "record counts, needed first"),
    ("GetHeartrates", "6F 5B 70 02 00 00 00 8F", "one frame per record"),
    ("GetSports", "6F 54 70 02 00 00 00 8F", "steps; one frame per record"),
    ("GetSleepPoints", "6F 56 70 02 00 00 00 8F", "one frame per record"),
    ("GetWorkoutCount", "6F 66 70 01 00 00 8F", "payload[0] = number of workouts"),
    ("GetWorkouts", "6F 67 70 02 00 00 01 8F", "one frame per record"),
    ("DelSports", "6F 53 71 01 00 00 8F", "delete after sync, ACKed"),
    ("DelSleepPoints", "6F 55 71 01 00 00 8F", "delete after sync, ACKed"),
    ("DelHeartrates", "6F 5A 71 01 00 00 8F", "delete after sync, ACKed"),
    ("DelStress", "6F 5A 71 01 00 02 8F", "delete after sync, ACKed"),
    ("DelBlood", "6F 5A 71 01 00 03 8F", "delete after sync, ACKed"),
    ("DelWorkouts", "6F 68 71 01 00 00 8F", "delete after sync, ACKed"),
]

V2_RECORDS = [
    ("SpO2 (type 6)", 5, "time u32, spo2 u8", "spo2.setTime(BytesUtils.bytesToLong(bArr, i, i3) * 1000);"),
    ("Stress (type 5)", 5, "time u32, stress u8", "stress.setTime(BytesUtils.bytesToLong(bArr, i, i3) * 1000);"),
    ("Heart rate (type 4)", 5, "time u32, bpm u8", 'parseDataPackets(list, 5, "parseHeartData"'),
    ("Sleep (type 3)", 5, "time u32, SleepPointState u8", "sleepPoint.setTime(BytesUtils.bytesToLong(bArr, i, i3) * 1000);"),
    ("Steps (type 7)", 28, "time u32, step u32, calorie u32 (x1000), distance u32, duration u32, "
     "staticCalorie u32 (x1000), average heart rate u8, sport type u8, 2 bytes not read",
     "sport.setStaticCalorie(BytesUtils.bytesToLong(bArr, i7, i8) * 1000);"),
]

EVENTS = [
    ("01", "D9, event u8", "DeviceEvent (section 8)", "if (b6 == -39 && cmd == 1)"),
    ("D8", "TLV list", "Type 00: 12/13 workout status 1/0, 14/15 SpO2 monitor status 1/0, 16 GPS request, "
     "otherwise a DeviceEvent (16 is also passed on as one). Type 0C: Bluetooth state. Type 0D: AGPS, two u32 times", "if (cmd == -40)"),
    ("D0", "op u8, [volume u8]", "Music: 0 play, 1 pause, 2 previous, 3 next, 4 set volume (payload[1]), 5 volume up, "
     "6 volume down. If the frame type byte is 70, it means Enter", "type == 112 ? MusicOperation.Enter : MusicOperation.valueOf(b6)"),
    ("D1", "op u8, ...", "Camera: 1 exit; 2 enter; 3 burst ([1] = seconds, [2] = count); **any other value = shutter**. "
     "If op = 2 and payload > 12 bytes, TLVs follow from payload[1]: 02 width, 03 height, 04 integer passed with the preview",
     "if (cmd == BytesUtils.intToByte(209))"),
    ("D2", "state u8", "Find Phone: 0 = start ringing, otherwise stop", "if (cmd == BytesUtils.intToByte(ErrorCode.SIFLI_PUSH_SLICE_ERROR))"),
    ("DC", "op u8", "1 = reject the incoming call", "if (cmd == BytesUtils.intToByte(ErrorCode.SIFLI_PUSH_FILE_NOT_EXIST))"),
    ("DD", ">= 13 bytes; [12..] UTF-8", "SMS contact. The phone replies on 8003: 6F 01 81 02 00 DD 01 8F", "if (cmd == BytesUtils.intToByte(221))"),
    ("E8", "[1..] UTF-8", "Reject the call with this message", "if (cmd == BytesUtils.intToByte(232))"),
    ("E3", "charging u8, battery u8, [saving u8]", "Battery change; 1 = charging, 1 = saving mode", "boolean z3 = data.length >= 3 && data[2] == 1;"),
    ("E4", "workout data", "Realtime workout data (fields not expanded here)", "if (cmd == BytesUtils.intToByte(228))"),
    ("E0", "TLV list", "Realtime values, table below", "if (cmd != BytesUtils.intToByte(224)"),
    ("D5", "stream", "Voice / opus stream (not expanded here)", "if (cmd == -43)"),
    ("D6", "TLV list", "AI assistant events (not expanded here)", "if (cmd == -42)"),
]

E0_TLVS = [
    (0, "watchface id"), (1, "heart rate"), (2, "stress"), (3, "SpO2"), (4, "realtime heart rate"),
    (5, "realtime stress"), (6, "realtime SpO2"), (7, "step goal"), (8, "calorie goal"), (9, "distance goal"),
    (10, "duration goal"), (11, "activity, 15 bytes: step u32, distance u32, calorie u32, duration u16, count u8"),
    (12, "battery"), (13, "watchface name, UTF-8"), (14, "weather unit"), (15, "unit"),
    (17, "SpO2 u8, time u32"), (18, "storage, 8 bytes: two u32"), (20, "drink-water records"), (21, "not worn"),
    (22, "monitor stopped (DataType)"), (23, "u8 value, time u32"), (24, "u8 value, time u32"),
    (25, "float32 value, time u32"), (26, "float32 value, time u32"), (27, "recognised workout type u8"),
    (28, "reminder type u8, then optional data"), (29, "6 bytes: bpm u8, resting u8, time u32"),
    (30, "u8 value, time u32"), (31, "u8 value, time u32"),
]

SIFLI_MESSAGES = [
    ("EntireStartRequest", 0, "type u16 | phoneType u8 (Android = 2, iOS = 1) | allFilesLen u32",
     "request/SFWatchfaceEntireStartRequest.java", "ByteUtil.mergeArrays(ByteUtil.mergeArrays(ByteUtil.intTo2Bytes(i), new byte[]{(byte) i2}), ByteUtil.intTo4Bytes(i3))",
     lambda: sifli_msg(0, u16(5) + b"\x02" + u32(4096))),
    ("FileStartRequest", 2, "fileLen u32 (including any padding and CRC trailer) | nameLen u16 | name UTF-8",
     "request/SFWatchfaceFileStartRequest.java", "ByteUtil.mergeArrays(ByteUtil.mergeArrays(intTo4Bytes, ByteUtil.intTo2Bytes(bytes.length)), bytes)",
     lambda: sifli_msg(2, u32(4096) + u16(5) + b"/a.js")),
    ("FileDataRequest", 4, "index u32 (1-based slice number) | slice data",
     "request/SFWatchfaceFileDataRequest.java", "ByteUtil.mergeArrays(ByteUtil.intTo4Bytes(i), bArr)",
     lambda: sifli_msg(4, u32(1) + b"\xAA\xBB")),
    ("FileEndRequest", 6, "empty", "request/SFWatchfaceFileEndRequest.java", "super(6);", lambda: sifli_msg(6)),
    ("EntireEndRequest", 8, "empty", "request/SFWatchfaceEntireEndRequest.java", "super(8);", lambda: sifli_msg(8)),
    ("LoseCheckRsp (phone -> watch)", 11, "empty", "request/SFWatchfaceLoseCheckRspRequest.java", "super(11);", lambda: sifli_msg(11)),
    ("TerminateRequest", 12, "reason u8 (the manager sends 10)", "request/SFWatchfaceTeminateRequest.java", "super(12);",
     lambda: sifli_msg(12, b"\x0A")),
    ("FileSpaceRequest", 13, "blocks u32", "request/SFWatchfaceFileSpaceRequest.java", "super(13);", lambda: sifli_msg(13, u32(3))),
    ("VideoDataRequest, dataType 0 or 1", 15, "dataType u8 | nameLen u16 | name | fileLen u32 | index u32 (= 1) | data",
     "request/SFWatchfaceVideoDataRequest.java", "ByteUtil.intTo4Bytes(i2)), ByteUtil.intTo4Bytes(this.index)), bArr)", None),
    ("VideoDataRequest, other dataType", 15, "dataType u8 | index u32 | data",
     "request/SFWatchfaceVideoDataRequest.java", "ByteUtil.mergeArrays(ByteUtil.mergeArrays(new byte[]{(byte) i}, ByteUtil.intTo4Bytes(i2)), bArr)", None),
]

FACTORY = "packet/factory/SFWatchfaceResponseFactory.java"
SIFLI_RESPONSES = [
    ("EntireStartResponse", 1, "[2] result u16 | [4] maxDataLen u16 | [6] version u16 | [8] blockLength u16 | [10] blockLeft u32",
     "Fields after result are read only if the message has >= 6 / 8 / 10 / 14 bytes, else 0",
     "bArr.length >= 14 ? ByteUtil.parseBytesToInt32(ByteUtil.copyFrom(bArr, 10, 4)) : 0L"),
    ("FileStartResponse", 3, "[2] result u16", ">= 4 bytes", "new SFWatchfaceFileStartResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)))"),
    ("FileDataResponse", 5, "[2] result u16 | [4] expectIndex u32", "expectIndex = -1 if the message has < 8 bytes",
     "new SFWatchfaceFileDataResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)), bArr.length >= 8"),
    ("FileEndResponse", 7, "[2] result u16", ">= 4 bytes", "new SFWatchfaceFileEndResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)))"),
    ("EntireEndResponse", 9, "[2] result u16", ">= 4 bytes", "new SFWatchfaceEntireEndResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)))"),
    ("LoseCheck (watch -> phone)", 10, "[2] result u16 | [4] expectIndex u32", ">= 8 bytes required",
     "new SFWatchfaceLoseCheckReqResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)), ByteUtil.parseBytesToInt32(ByteUtil.copyFrom(bArr, 4, 4)))"),
    ("FileSpaceResponse", 14, "[2] result u16", ">= 4 bytes", "new SFWatchfaceSpaceResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)))"),
    ("VideoDataResponse", 16, "[2] result u16 | [4] expectIndex u32", "expectIndex = -1 if < 8 bytes",
     "new SFWatchfaceVideoDataResponse(ByteUtil.parseBytesToInt16(ByteUtil.copyFrom(bArr, 2, 2)), bArr.length >= 8"),
]

PUSH_TASK = SFW + "task/SFWatchfacePushFileTask.java"
H_MGR = HSF + "transfer/SifliPushFileManager.java"
SIFLI_CITES = [
    ("service 00000000-0000-0000-6473-5F696C666973", SFC + "blecore/SFBLEManager.java", 'TARGET_SERVICE_UUID = "00000000-0000-0000-6473-5F696C666973"'),
    ("write and notify characteristic", SFC + "blecore/SFBLEManager.java", 'TARGET_CHARICTER_WRITE_UUID = "00000000-0000-0200-6473-5F696C666973"'),
    ("vendor SDK requests MTU 247", SFC + "blecore/SFBLEManager.java", "new RequestMtuAction(247)"),
    ("first fragment = mtu-7, later = mtu-5", SFC + "serialtransport/SFSerialTransportPack.java", "int i2 = i - 7; int i3 = i - 5;"),
    ("length present for flags 0 and 1 only", SFC + "serialtransport/SFSerialTransportPack.java", "int i2 = (b == 0 || b == 1) ? 4 : 2;"),
    ("length = whole message", SFC + "serialtransport/SFSerialTransportPack.java", "arrayList2.get(0).serialDataLength = bArr.length;"),
    ("receive: always a 4-byte header", SFC + "serialtransport/SFSerialTransportPack.java", "new SFSerialTransportPack(bArr[0], bArr[1], ByteUtil.parseBytesToInt16(new byte[]{bArr[2], bArr[3]}), copyDataFrom(bArr, 4, bArr.length - 4))"),
    ("message header", SFW + "packet/request/SFWatchfaceRequestPacket.java", "bArr[2] = intTo2Bytes2[0]; bArr[3] = intTo2Bytes2[1];"),
    ("the Huawo port uses the same fragment sizes, expressed from chunk = mtu-3", HSF + "transfer/SifliSerialTransportPack.java", "int i2 = i - 4; int i3 = i - 2;"),
    ("QuickJS push uses type 5 and 4096-byte slices", H_MGR, "SifliPushFileManager.this.onUnzipComplete(z2, str, 5, i, z);"),
    ("maxDataLen 0 aborts", H_MGR, "if (sifliWatchfaceEntireStartResponse.getMaxDataLen() == 0)"),
    ("version <= 0 skips the space request", H_MGR, "if (sifliWatchfaceEntireStartResponse.getVersion() <= 0)"),
    ("name = path below the unzip directory", H_MGR, 'new SifliFile(str3.replace(this.cacheFileDir, ""), str3)'),
    ("trailer used for type 3 or byteAlign", SFW + "modules/pushfile/SFPushInfoMaker.java", "if (i == 3 || z)"),
    ("pad byte is 0x20 for type 5, else 0", SFW + "modules/pushfile/SFPushInfoMaker.java", "byte b = i == 5 ? (byte) 32 : (byte) 0;"),
    ("file padding length", SFC + "util/FileUtil.java", "int i = ((int) (4 - (length % 4))) % 4;"),
    ("CRC covers file + padding", SFC + "util/FileUtil.java", "CRC32MPEG2.CRC32MPEG2GetValue(bArr, i, i3)"),
    ("whole-push command timeout 20 s", SFC + "task/SFTaskBase.java", "this.countDownTimer.startTimer(20);"),
    ("LoseCheck result 2 fails at the third", PUSH_TASK, "if (i2 >= 3)"),
    ("CRC polynomial 0x04C11DB7", SFC + "util/CRC32MPEG2.java", "(i4 << 1) ^ 79764919"),
    ("SPP magic", SFC + "serialtransport/SFSocketPacket.java", "MAGIC = 1397048134;"),
    ("SPP layout", SFC + "serialtransport/SFSocketPacket.java", "order.putInt(MAGIC); order.putInt(bArr.length); order.put(b); order.put(new byte[3]); order.put(bArr); order.putInt(CRC32MPEG2.CRC32MPEG2GetValue(bArr));"),
    ("LoseCheck result 7 = resend", PUSH_TASK, "if (sFWatchfaceLoseCheckReqResponse.getResult() == 7)"),
    ("LoseCheck result 8 = abort", PUSH_TASK, "if (sFWatchfaceLoseCheckReqResponse.getResult() == 8)"),
    ("LoseCheck result 2 = transport error", PUSH_TASK, "if (sFWatchfaceLoseCheckReqResponse.getResult() == 2)"),
    ("FileData result 4 = resume from expectIndex", PUSH_TASK, "int expectIndex = ((int) sFWatchfaceFileDataResponse.getExpectIndex()) - 1;"),
]

ENUMS = [
    ("SocialType (PushMessage)", MOD + "SocialType.java"), ("Control (ControlDevice)", MOD + "Control.java"),
    ("FeatureSwitchType (bit numbers)", MOD + "FeatureSwitchType.java"), ("SleepPointState", MOD + "SleepPointState.java"),
    ("WeekDay (bit masks)", MOD + "WeekDay.java"), ("ReminderType", MOD + "ReminderType.java"),
    ("RepeatPeriodUnit", MOD + "RepeatPeriodUnit.java"), ("TimeFormat", MOD + "TimeFormat.java"),
    ("DeviceEvent (events 01 and D8)", "com/huawo/sdk/bluetoothsdk/interfaces/event/DeviceEvent.java"),
    ("ActivityDataType (command BD)", SDK + "wl/models/ActivityDataType.java"),
]


# --------------------------------------------------------------------------
# Build
# --------------------------------------------------------------------------
def hx(data):
    return " ".join(f"{b:02X}" for b in data)


def check_template(S, spec, rel):
    """Compare a described frame byte-for-byte with the literal in the source."""
    want = re.findall(r"<[^>]+>|\S+", spec["template"])
    literals = [f["bytes"] for f in frame_literals(S, rel) if f["kind"] == "literal"]
    if not literals and spec["name"] == "SetDeviceTime":
        return "register dump"
    for got in literals:
        if len(got) == len(want) and all(
                (g.startswith("<") and w.startswith("<")) or g == w for g, w in zip(got, want)):
            return "literal"
    S.errors.append(f"{rel}: template {spec['template']} does not match {literals}")
    return "MISMATCH"


def build(S):
    out = {"frame": {
        "layout": "6F | cmd u8 | type u8 | N u16 LE | payload (N bytes) | 8F", "overhead": 6,
        "checksum": None, "sequence_number": None, "escaping": None,
        "types": {"70": "get", "71": "set", "80/81": "phone -> watch without reply (8003)"},
        "ack": "6F ?? ?? 02 00 <request cmd> <status, 0 = ok> 8F",
        "evidence": [{"fact": f, "source": S.cite(r, s)} for f, r, s in BASE_CITES]}}
    uuid_rel = SDK + "core/model/BleUUID.java"
    out["uuids"] = dict(re.findall(r'String (\w+) = "([0-9a-fA-F-]+)"', S.read(uuid_rel)))

    groups = []
    for title, specs in command_specs():
        rows = []
        for sp in specs:
            rel = OPS + sp["file"]
            row = {"name": sp["name"], "source": S.cite(rel, "class " + sp["name"]), "channel": sp["ch"],
                   "request": sp.get("template") or sp["layout"]}
            if "template" in sp:
                row["checked_against"] = check_template(S, sp, rel)
            for key, dst in (("request", "request_fields"), ("response", "response")):
                val = sp.get(key)
                if isinstance(val, list):
                    val = [dict(zip(("offset", "size", "type", "name", "meaning"), f)) for f in val]
                if val:
                    row[dst] = val
            row["tlvs"] = [dict(zip(("tag", "name", "meaning"), t)) for t in sp.get("tlvs", [])]
            row["notes"] = sp.get("notes", [])
            row["examples"] = [{"input": d, "frame": hx(f())} for d, f in sp.get("examples", [])]
            row["evidence"] = [S.cite(*(c if isinstance(c, tuple) else (rel, c))) for c in sp["cite"]]
            rows.append(row)
        groups.append({"title": title, "commands": rows})
    out["commands"] = groups

    legacy = []
    for name, tmpl, note in LEGACY_SYNC:
        rel = OPS + name + ".java"
        check_template(S, {"template": tmpl, "name": name}, rel)
        legacy.append({"name": name, "request": tmpl, "note": note, "source": S.cite(rel, "class " + name)})
    num_rel, num = OPS + "GetActivityNum.java", []
    for i, f in enumerate(("Sport", "Sleep", "Heartrate", "Hrv", "Pai", "Vo2max", "TrainLoad")):
        num.append({"offset": i * 2, "size": 2, "name": f[0].lower() + f[1:] + "Num"})
        if i > 1:
            S.cite(num_rel, f"this.activityNum.set{f}Num(BytesUtils.bytesToInt(businessBytes, {i*2}, {i*2+2}));")
    S.cite(num_rel, "bytesToInt = BytesUtils.bytesToInt(businessBytes, 0, 2);")
    S.cite(num_rel, "this.activityNum.setSportNum(bytesToInt); this.activityNum.setSleepNum(bytesToInt2);")
    out["history_legacy"] = {
        "requests": legacy, "activity_num": num,
        "heartrate": record_fields(S, MOD + "Heartrate.java", r"public Heartrate\(byte\[\] bArr\)"),
        "sport": record_fields(S, MOD + "Sport.java", r"public Sport\(byte\[\] bArr\)"),
        "sleep_point": record_fields(S, MOD + "SleepPoint.java", r"public SleepPoint\(byte\[\] bArr\)"),
        "workout": record_fields(S, MOD + "Workout.java", r"public Workout\(byte\[\] bArr\)")}
    out["history_v2"] = {
        "head_request": "6F BD 70 03 00 <dataType> 00 00 8F", "data_request": "6F BD 70 03 00 <dataType> 01 00 8F",
        "records": [{"name": n, "size": z, "layout": l, "source": S.cite(RE_WL, c)} for n, z, l, c in V2_RECORDS],
        "workout_base_fields": workout_v2_fields(S),
        "evidence": [S.cite(*c) for c in (
            (SDK + "wl/task/GeActivityHead.java", "new byte[]{111, -67, 112, 3, 0, (byte) this.dataType.getValue(), 0, 0, -113}"),
            (SDK + "wl/task/GeActivityHead.java", "BytesUtils.bytesToInt(businessBytes, 0, 2)"),
            (SDK + "wl/task/GeActivityHead.java", "BytesUtils.bytesToInt(businessBytes, 2, 6)"),
            (SDK + "wl/task/GeActivityHead.java", "BytesUtils.bytesToInt(businessBytes, 6, 8)"),
            (SDK + "wl/task/GetActivityDataV2.java", "(byte) this.dataType.getValue(), (byte) (getCurrentPackageIndex() + 1), 0, -113}"),
            (RE_WL, "int i8 = next[2] & 255;"), (RE_WL, "i4 = BytesUtils.bytesToInt(next, 3, 5);"),
            (RE_WL, "WORKOUT_BASE_LENGTH = 256;"), (RE_WL, "WORKOUT_HEADER_LENGTH = 316;"),
            (SDK + "BluetoothSDK.java", "void getSpo2V2("), (SDK + "BluetoothSDK.java", "void getStressV2("))]}
    out["history_ls"] = {
        "request": "6F BE 70 0B 00 <t> <t> 08 <start u32> <end u32> 8F",
        "evidence": [S.cite(*c) for c in (
            (OPS + "GetSpo2ForLS.java", "{111, -66, 112, intToBytes[0], intToBytes[1], 6, 6, 8, 0, 0, 0, 0, 0, 0, 0, 0, -113}"),
            (OPS + "GetStressForLS.java", "{111, -66, 112, intToBytes[0], intToBytes[1], 5, 5, 8, 0, 0, 0, 0, 0, 0, 0, 0, -113}"),
            (OPS + "GetSpo2ForLS.java", "else if (i2 == 11)"), (OPS + "GetStressForLS.java", "else if (i2 == 10)"),
            (OPS + "GetSpo2NumForLS.java", "class GetSpo2NumForLS"), (OPS + "GetStressNumForLS.java", "class GetStressNumForLS"))]}
    for missing in ("GetSpo2", "GetStress"):
        if os.path.exists(S.path(OPS + missing + ".java")):
            S.errors.append(f"{missing}.java exists after all; update the spec text")

    out["events"] = [{"cmd": c, "payload": p, "meaning": m, "source": S.cite(RE_DM, s)} for c, p, m, s in EVENTS]
    out["event_e0_tlvs"] = [{"type": t, "meaning": m, "source": S.cite(RE_DM, f"case {t}: ")} for t, m in E0_TLVS]
    S.cite(RE_DM, "BytesUtils.bytesToLong(data6, 8, 12), BytesUtils.bytesToLong(data6, 12, 14), data6[14]")
    S.cite(MOD + "ActivityRealtimeData.java", "this.step = j; this.distance = j2; this.calorie = j3; this.duration = j4; this.count = j5;")

    pk = SFW + "packet/"
    out["sifli"] = {
        "command_types": S.int_constants(pk + "SFWatchfaceCommandType.java"),
        "watchface_types": S.int_constants(pk + "SFWatchfaceType.java"),
        "requests": [{"name": n, "command": c, "body": b, "source": S.cite(pk + f, s),
                      "example": hx(ex()) if ex else None} for n, c, b, f, s, ex in SIFLI_MESSAGES],
        "responses": [{"name": n, "command": c, "layout": l, "note": t, "source": S.cite(SFW + FACTORY, s)}
                      for n, c, l, t, s in SIFLI_RESPONSES],
        "evidence": [{"fact": f, "source": S.cite(r, s)} for f, r, s in SIFLI_CITES]}
    out["enums"] = {n: S.enum(r) for n, r in ENUMS}
    out["error_codes"] = S.int_constants(SDK + "error/ErrorCode.java")
    out["op_inventory"] = inventory(S)
    out["qjs"] = build_qjs(S)
    return out


QJS_MEANING = {
    "STEPS_NUM": ("Steps", "text"), "CALORIE_NUM": ("Calories", "text"), "HEARTRATE_NUM": ("Heart rate", "text"),
    "TEMPERATURE_NUM": ("Weather temperature", "text"), "BATTERY_NUM": ("Battery level", "text"),
    "HOUR_NUM": ("Hour digits", "text"), "MINUTE_NUM": ("Minute digits", "text"), "SECOND_NUM": ("Second digits", "no use found"),
    "DATE_NUM": ("Date: day of month", "text; raw in the check-in calendar"), "WEATHER_NUM": ("Weather", "no use found"),
    "WEEK_DATA": ("Weekday, images 00-06", "enum"), "TEMPERATURE_TYPE_NUM": ("Temperature type", "no use found"),
    "DISTANCE_NUM": ("Distance", "text"), "HOUR_POINTER": ("Hour hand", "percent"), "MINUTE_POINTER": ("Minute hand", "percent"),
    "SECOND_POINTER": ("Second hand", "percent"), "ACTIVITY_TIME": ("Activity duration", "text"),
}


def build_qjs(S):
    ids_rel = WF + "qjs/QjsValueType.java"
    ids, uses, access, deps = S.enum(ids_rel), {}, {}, []
    for root, _, files in os.walk(S.path(WF)):
        for f in sorted(files):
            if not f.endswith(".java"):
                continue
            rel = os.path.relpath(os.path.join(root, f), S.src)
            for no, line in enumerate(S.read(rel).split("\n"), 1):
                if rel != ids_rel:
                    for n in re.findall(r"QjsValueType\.([A-Z_]+)\.getValue", line):
                        uses.setdefault(n, []).append(f"{rel}:{no}")
                for kind in re.findall(r"app_db_get_val_(\w+)", line):
                    access.setdefault(kind, set()).add(f[:-5])
                m = re.search(r'new Dependence\(("?)(\w+)"?, "([\w.]+)"\)', line)
                if m and rel != WF + "qjs/Dependence.java":
                    mod = m.group(2) if m.group(1) else re.search(
                        r'%s = "(\w+)"' % m.group(2), S.read(rel)).group(1)
                    deps.append((f[:-5], mod, m.group(3)))
    rows = []
    for n, v in ids:
        if n == "NONE":
            continue
        if n not in QJS_MEANING:
            S.errors.append(f"{ids_rel}: undocumented id {n}")
            continue
        used = uses.get(n, [])
        if bool(used) == (QJS_MEANING[n][1] == "no use found"):
            S.errors.append(f"QJS id {n}: usage claim does not match sources: {used}")
        rows.append({"id": v, "name": n, "meaning": QJS_MEANING[n][0], "accessor": QJS_MEANING[n][1],
                     "source": S.cite(ids_rel, f"{n}({v})"), "used_in": used})
    W = WF + "qjs/widgets/"
    cal, enc, rot = W + "CheckInCalendarWidget.java", W + "EncoderWidget.java", W + "RotatingAnimationWidget.java"
    extra = [(333, "Weather icon, 15 images 00-14", "enum", WF + "custom/widget/WeatherTA.java", "optionWidget.setValueType(333);"),
             (411, "Encoder (crown) action: 17 and 18 are the two directions", "enum", rot, "function(idx, val)\", str, 411)"),
             (412, "Check-in calendar, second argument of set_value", "raw", cal, "lv.app_db_get_val_raw(%d);\\n\", str3, 412)"),
             (416, "Check-in calendar, week mode (widget's default value type)", "not read directly", cal, "setValueType(416);"),
             (420, "Check-in calendar, first argument of set_value; also the bound id", "raw", cal, "function(idx, val)\", str, 420)")]
    low = " ".join(n.lower() for n, _ in ids)
    for word in ("spo2", "oxygen", "stress", "sleep"):
        if word in low:
            S.errors.append(f"QjsValueType now contains '{word}'; update QJS text")
    return {"ids": rows,
            "extra_ids": [{"id": i, "meaning": m, "accessor": a, "source": S.cite(r, s)} for i, m, a, r, s in extra],
            "accessors": {k: sorted(v) for k, v in sorted(access.items())},
            "dependencies": sorted(deps),
            "evidence": [S.cite(*c) for c in (
                (enc, "this.encoder = new encoder(this.root());"),
                (enc, "lv.app_set_data_demand(5, 1);\\n\\t\\tthis.encoder.release();"),
                (enc, "lv.app_set_data_demand(5, 0);\\n\\t\\tthis.encoder.request();"),
                (rot, "if (this.encoder_action == 17)"), (rot, "else if (this.encoder_action == 18)"),
                (W + "PointerWidget.java", ")/10000);"), (WF + "qjs/Dependence.java", 'BASE_PATH = "/support_script/qjs/"'))]}


# --------------------------------------------------------------------------
# Markdown
# --------------------------------------------------------------------------
def table(head, rows):
    esc = lambda c: str("" if c is None else c).replace("|", "\\|")
    return ["| " + " | ".join(head) + " |", "|" + "---|" * len(head)] + \
           ["| " + " | ".join(esc(c) for c in r) + " |" for r in rows] + [""]


def short(src):
    return "`" + src.replace("com/huawo/sdk/bluetoothsdk/", "sdk/").replace("com/sifli/", "sifli/") + "`"


def render_spec(d):
    o = ["# Watch BLE protocol specification", "",
         "Generated by `extract_protocol.py` from the decompiled app. Do not edit by hand.", "",
         "- All integers are little-endian unless stated. `u8/u16/u32` are unsigned; frame bytes are hex.",
         "- Request offsets count from the start of the frame. Response offsets count from the start of the payload "
         "(frame offset minus 5).",
         "- `sdk/` = `com/huawo/sdk/bluetoothsdk/`, `sifli/` = `com/sifli/`. A path starting with `@` is one of the "
         "two classes re-decompiled from the original DEX because jadx skipped their methods in the main tree.",
         "- \"Not stated\" means the app's code does not reveal it. Nothing here was tested against a real watch.", ""]
    f = d["frame"]
    o += ["## 1. Frame format", "", "```", "offset  0    1    2     3..4       5 .. 5+N-1   5+N",
          "        6F   cmd  type  N (u16)    payload      8F", "```", "",
          "Total length is N + 6. There is no checksum, sequence number or byte escaping. "
          "What looks like a sub-command is simply the first payload byte, by convention of each command.", ""]
    o += table(["type byte", "meaning"], [("70", "get request"), ("71", "set request"),
                                          ("80, 81", "phone to watch with no reply, sent on 8003")])
    o += ["**Set reply (ACK).** Exactly 8 bytes: `6F ?? ?? 02 00 <request cmd> <status> 8F`. Status 0 is success; any "
          "other value is passed to the app as an error code. The SDK checks only the total length, byte 5 and byte 6, "
          "so the `??` bytes are unknown.", "",
          "**Get reply.** Same frame layout with the request's `cmd`. The SDK checks byte 0, byte 1 and the length. "
          "It does not check the type byte or the trailer.", ""]
    o += table(["Fact", "Source"], [(e["fact"], short(e["source"])) for e in f["evidence"]])
    o += ["## 2. GATT transport", ""]
    o += table(["Constant in BleUUID.java", "UUID"], [(k, f"`{v}`") for k, v in d["uuids"].items()])
    o += ["| Characteristic | Use |", "|---|---|", "| 8001 write / 8002 notify | get and set requests and their replies |",
          "| 8003 write | phone to watch, no reply |", "| 8004 notify | events started by the watch (section 6) |",
          "| 8005 write / 8006 notify | file data channel (not covered here) |", "",
          "**Long frames, phone to watch.** The frame is cut into plain chunks with no per-chunk header. Chunk size is "
          "ATT MTU - 3 (20 until an MTU is negotiated). Chunks go out in order, each after the previous write succeeds, "
          "with a 100 ms interval.", "",
          "**Long frames, watch to phone (8002).** Append notifications until N + 6 bytes have arrived. "
          "Events on 8004 must fit in one notification: the SDK does not reassemble them.", "",
          "**One request at a time.** The SDK sends the next data request only after the current one finishes or times out (10 s).", "",
          "## 3. Shared encodings", "",
          "- **TLV:** `type u8, len u8, data`. Two rarer forms use a u16 or u32 length. PushMessage has its own layout.",
          "- **CRC-16 (quick replies only):** CCITT-FALSE, polynomial 1021, init FFFF, not reflected, no final XOR, sent low byte first.",
          "- **Text limits:** `subBytesOfMaxLength` cuts UTF-8 text by bytes. For multi-byte text it can leave one stray "
          "lead byte at the end. Cut on a character boundary in your own code.", "", "## 4. Commands", ""]
    for g in d["commands"]:
        o += [f"### {g['title']}", ""]
        for c in g["commands"]:
            o += [f"#### {c['name']}", "", f"Channel: {c['channel']}. Source: {short(c['source'])}", "",
                  "```", c["request"], "```", ""]
            if "request_fields" in c:
                o += table(["Frame offset", "Size", "Type", "Field", "Meaning"],
                           [tuple(x.values()) for x in c["request_fields"]])
            is_get = isinstance(c.get("response"), list)
            if c["tlvs"] and not is_get:
                o += table(["Tag / position", "Field", "Meaning"], [tuple(t.values()) for t in c["tlvs"]])
            if is_get:
                o += ["Response payload:", ""] + table(["Payload offset", "Size", "Type", "Field", "Meaning"],
                                                       [tuple(x.values()) for x in c["response"]])
                if c["tlvs"]:
                    o += table(["TLV type", "Field", "Meaning"], [tuple(t.values()) for t in c["tlvs"]])
            else:
                o += ["Response: " + (f"8-byte ACK, `6F ?? ?? 02 00 {c['request'].split()[1]} <status> 8F`."
                                      if c["response"] == ACK else "none."), ""]
            o += [f"- {n}" for n in c["notes"]] + ([""] if c["notes"] else [])
            for e in c["examples"]:
                o += [f"Example, {e['input']}:", "", "```", e["frame"], "```", ""]
    h = d["history_legacy"]
    fld = lambda rows: [(x["offset"], x["size"], x["name"], x.get("min_payload"), x.get("note")) for x in rows]
    cols = ["Payload offset", "Size", "Field", "Read if payload >=", "Note"]
    o += ["## 5. Health history", "",
          "The app has three separate implementations. The SDK alone does not show which one a given watch uses, so try "
          "them on the device. **There are no classes named GetSpo2 or GetStress**: SpO2 and stress exist only in 5.2 and 5.3.", "",
          "### 5.1 One frame per record (GetHeartrates, GetSports, GetSleepPoints, GetWorkouts)", "",
          "1. Send GetActivityNum (or GetWorkoutCount) to learn the number of records. If it is 0, send nothing more.",
          "2. Send the get request once. The watch answers with that many complete `6F..8F` frames.",
          "3. The Del* commands clear the records.", ""]
    o += table(["Command", "Frame", "Note", "Source"], [(r["name"], f"`{r['request']}`", r["note"], short(r["source"])) for r in h["requests"]])
    o += ["**GetActivityNum response** (u16 each; at least 4 bytes, later fields optional):", ""]
    o += table(["Payload offset", "Size", "Field"], [tuple(x.values()) for x in h["activity_num"]])
    for title, key, note in (("GetHeartrates record", "heartrate", ""),
                             ("GetSports (steps) record", "sport", "Bytes 22-23 are not read. The staticCalorie field is read as 3 bytes, "
                              "although the code requires 28 bytes; it may really be a u32 at offset 24."),
                             ("GetSleepPoints record", "sleep_point", "State values: SleepPointState, section 8."),
                             ("GetWorkouts record", "workout", "Later rows override earlier ones: with >= 30 bytes bpm becomes a u32, and with "
                              ">= 139 bytes type comes from offset 137. Bytes 139-146 are not read.")):
        o += [f"**{title}:**", ""] + table(cols, fld(h[key])) + ([note, ""] if note else [])
    v = d["history_v2"]
    o += ["### 5.2 Packed records, command BD (getSpo2V2, getStressV2 and others)", "",
          "1. Head request: `" + v["head_request"] + "`, dataType from ActivityDataType (SpO2 = 06, stress = 05).",
          "2. Head reply payload: packageSeq u16 at 0, dataLength u32 at 2, packageCount u16 at 6.",
          "3. Data request, sent once: `" + v["data_request"] + "`. The watch then sends packageCount frames.",
          "4. First data payload: seq u16 (= 1), version u8, record count u16, then records from offset 5. Later payloads: "
          "seq u16, then records from offset 2.",
          "5. Join the record bytes before splitting: a record can span two packets.", ""]
    o += table(["Record", "Bytes", "Layout (in order)", "Source"], [(r["name"], r["size"], r["layout"], short(r["source"])) for r in v["records"]])
    o += ["**Workout record (type 1):** 256-byte base, then 15 descriptors of 4 bytes (varType u8, varLength u8, varCount u16), "
          "316 bytes in all, then the variable sections in descriptor order. Section types: 1 heart rate (time u32 + bpm u8 if "
          "varLength is 5, else bpm is the last byte); 2 pace (time u32 + pace u16 if 6, else the last 2 bytes); "
          "3 distance (time, distance, step, u32 each); 4 step (time, step, u32 each).", ""]
    o += table(["Base offset", "Size", "Field", "Note"], [tuple(x.values()) for x in v["workout_base_fields"]])
    o += ["### 5.3 Time-range query, command BE (GetSpo2ForLS, GetStressForLS and others)", "",
          "- Count: `6F BE 70 0B 00 00 <t> 08 <start u32> <end u32> 8F`. The reply is a TLV list of counts: 1 sport, 2 active, "
          "3 sleep, 4 heart rate, 5 stress, 6 SpO2.",
          "- Data: `" + d["history_ls"]["request"] + "` with t = 06 for SpO2 or 05 for stress. Times are epoch seconds.",
          "- The watch sends `count` frames. Each payload is a run of varint (LEB128) key/value pairs: key 0 = absolute time in "
          "seconds; 1 = that time plus value; 2 = that time minus value; 11 = SpO2 value; 10 = stress value.", "",
          "Sources: " + ", ".join(short(x) for x in v["evidence"] + d["history_ls"]["evidence"]), "",
          "## 6. Events from the watch (8004)", "",
          "Normal frames whose `cmd` is one of these. Offsets are payload offsets.", ""]
    o += table(["cmd", "Payload", "Meaning", "Source"], [(e["cmd"], e["payload"], e["meaning"], short(e["source"])) for e in d["events"]])
    o += ["**Event E0 TLVs.** Types 16 and 19 are ignored by the app.", ""]
    o += table(["Type (decimal)", "Meaning"], [(e["type"], e["meaning"]) for e in d["event_e0_tlvs"]])
    s = d["sifli"]
    o += ["## 7. SiFli file push (watchface upload)", "",
          "A separate protocol on its own service. It does not use `6F..8F` frames.", "",
          "- Service `00000000-0000-0000-6473-5F696C666973`; write without response and notify both on "
          "`00000000-0000-0200-6473-5F696C666973`.", "",
          "### 7.1 SFSerialTransportPack", "", "```",
          "flag 0 (single), 1 (first):     cateID u8 | flag u8 | length u16 | data",
          "flag 2 (middle), 3 (last):      cateID u8 | flag u8 | data", "```", "",
          "- cateID is 4 for watchface push. `length` is the size of the whole message, not of this fragment.",
          "- **There is no CRC in this header.**",
          "- With mtu = min(ATT MTU, 247): a message shorter than mtu - 7 goes out as flag 0. Otherwise the first fragment holds "
          "mtu - 7 bytes and later ones up to mtu - 5. At 247 that is 240 and 242.",
          "- Notifications are always parsed with the 4-byte header and are not reassembled.", "",
          "### 7.2 Messages, phone to watch", "", "`command u16 | bodyLen u16 | body`", ""]
    o += table(["Message", "Command", "Body", "Example message (before 7.1 framing)", "Source"],
               [(r["name"], r["command"], r["body"], f"`{r['example']}`" if r["example"] else "", short(r["source"])) for r in s["requests"]])
    o += ["### 7.3 Messages, watch to phone", "",
          "`command u16 | fields`. **There is no length field**: result starts at offset 2. The SDK reads only the low command "
          "byte at offset 0 and ignores offset 1.", ""]
    o += table(["Message", "Command", "Fields by message offset", "Note", "Source"],
               [(r["name"], r["command"], r["layout"], r["note"], short(r["source"])) for r in s["responses"]])
    o += ["Result codes: 0 success, 2 serial transport error, 4 index error, 7 download not going, 8 device abort.", "",
          "### 7.4 SFWatchfaceCommandType and SFWatchfaceType", ""]
    o += table(["Command type", "Value"], sorted(s["command_types"], key=lambda x: x[1]))
    o += table(["Watchface type", "Value"], sorted(s["watchface_types"], key=lambda x: x[1]))
    o += ["### 7.5 Sequence", "",
          "1. EntireStartRequest, wait for the reply. QuickJS watchfaces use type 5. maxDataLen = 0 is a failure.",
          "2. If the reply's version > 0: FileSpaceRequest with blocks = sum over files of ceil(fileLen / blockLength).",
          "3. Slice size = min(4096, maxDataLen).",
          "4. Per file: FileStartRequest, wait; FileDataRequest for each slice, waiting for each reply; FileEndRequest, wait.",
          "5. EntireEndRequest, wait.", "",
          "- **Recovery:** FileDataResponse result 4 means continue from slice expectIndex (1-based). If expectIndex is beyond the "
          "last slice, send FileEndRequest.",
          "- **LoseCheck:** on result 7, send LoseCheckRsp, wait 1000 ms, then resend from expectIndex. Result 2 does the same but "
          "fails on the third occurrence. Result 8 aborts. expectIndex 0 is ignored.",
          "- **Timeouts:** 20 s for whole-push commands, 120 s for file start and end, 60 s per data packet.",
          "- **File names** are the path inside the zip with a leading `/`. Files go largest first, with .gif files after all others.",
          "- **File trailer:** for type 3, or when byteAlign is requested (never for type 8), each file gets padding to a multiple of "
          "4 (0x20 for type 5, otherwise 0x00) and then CRC-32/MPEG-2 of file plus padding, u32 LE. Polynomial 04C11DB7, init "
          "FFFFFFFF, not reflected, no final XOR. fileLen includes this trailer.", "",
          "### 7.6 Bluetooth Classic (SPP) variant, SFSocketPacket", "",
          "`46 43 45 53 | dataLen u32 | cateID u8 | 00 00 00 | data | CRC-32/MPEG-2 of data, u32`", ""]
    o += table(["Fact", "Source"], [(e["fact"], short(e["source"])) for e in s["evidence"]])
    o += ["## 8. Enums", ""]
    for name, vals in d["enums"].items():
        o += [f"### {name}", "", ", ".join(f"{n} = {v}" for n, v in vals), ""]
    o += ["## 9. All operation classes", "",
          "Every class in `interfaces/ops` and `wl/task`, parsed automatically. `<...>` is a Java expression. "
          "\"header\" and \"assembled\" frames are built in code, so only the fixed bytes are shown. Classes without a frame "
          "delegate to other operations or were not decompiled by jadx.", "",
          "SetFaceScreenForLS declares length 8 but carries 12 payload bytes in the app's code.", ""]
    rows = []
    for r in d["op_inventory"]:
        frames = []
        for fr in r["frames"]:
            body = " ".join(fr["bytes"]) if "bytes" in fr else ", ".join(f"[{k}]={v}" for k, v in fr["cells"].items())
            frames.append(f"{fr['kind']}: `{body}`")
        rows.append((r["class"], r["base"], "<br>".join(dict.fromkeys(frames)) or "-"))
    return "\n".join(o + table(["Class", "Base", "Frame"], rows))


def render_qjs(q):
    o = ["# QuickJS watchface data IDs", "",
         "Generated by `extract_protocol.py` from `com/huawo/watchface/`. Do not edit by hand.", "",
         "IDs are passed to `lv.app_db_get_val_*` and `bind` in a watchface script.", "", "## Data IDs (QjsValueType)", ""]
    o += table(["ID", "Name", "Meaning", "Accessor used by the app", "Defined in", "Used in"],
               [(r["id"], r["name"], r["meaning"], r["accessor"], "`" + r["source"].split("/")[-1] + "`",
                 ", ".join("`" + u.split("/")[-1] + "`" for u in r["used_in"]) or "-")
                for r in sorted(q["ids"], key=lambda r: r["id"])])
    o += ["## IDs hard-coded outside the enum", ""]
    o += table(["ID", "Meaning", "Accessor", "Source"],
               [(r["id"], r["meaning"], r["accessor"], "`" + r["source"].split("/")[-1] + "`") for r in q["extra_ids"]])
    o += ["## Not present", "",
          "**SpO2 has no ID in this code.** Neither do stress, sleep, month, year or AM/PM. The app only generates widgets for "
          "the IDs above. The firmware may support more, but these sources cannot show which.", "",
          "## Accessors", ""]
    desc = {"text": "string for labels", "enum": "index for selecting an image",
            "percent": "0-10000, scaled to an angle or a percentage", "raw": "raw value"}
    o += table(["Function", "Returns", "Widgets"], [(f"`lv.app_db_get_val_{k}(id)`", desc.get(k, ""), ", ".join(v)) for k, v in q["accessors"].items()])
    o += ["```js", "// text (GroupWidget)", "this.v = lv.app_db_get_val_text(0);", "this.label.set_text(this.v);",
          "this.label.bind(0, function(idx, val) {", "\tthis.v = lv.app_db_get_val_text(0);", "\tthis.set_text(this.v);", "});", "",
          "// clock hand (PointerWidget); angles are in tenths of a degree", "this.p = lv.app_db_get_val_percent(150);",
          "this.hand.set_value(this.p*(3600-0)/10000);", "```", "",
          "Inside a `bind` callback `this` is the widget, not the app. Values are read again in `resume()`.", "",
          "## Encoder (rotating crown)", "", "```js", 'import { encoder } from "/support_script/qjs/encoder.js"', "",
          "// start()", "this.encoder = new encoder(this.root());", "// resume()", "lv.app_set_data_demand(5, 1);",
          "this.encoder.release();", "// pause()", "lv.app_set_data_demand(5, 0);", "this.encoder.request();", "```", "",
          "`release()` is called on resume and `request()` on pause. That is the order in the source, even though it reads backwards.", "",
          "To react to rotation, bind ID 411 and read it with `lv.app_db_get_val_enum(411)`. RotatingAnimationWidget steps its frames "
          "forward on 17 and backward on 18. The sources do not say which physical direction each one is.", "",
          "## Support modules", "", "Every script also imports `* as lv from \"lv\"` and `{ app } from \"lvapp\"`.", ""]
    o += table(["Widget class", "Module", "File"], [(w, m, f"`/support_script/qjs/{f}`") for w, m, f in q["dependencies"]])
    return "\n".join(o + ["Sources: " + ", ".join("`" + e.replace(WF, "") + "`" for e in q["evidence"]), ""])


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", default="/tmp/decompiled/sources")
    ap.add_argument("--redecompiled", default="/tmp/meridian-redecomp")
    ap.add_argument("--out", default=os.path.dirname(os.path.abspath(__file__)))
    args = ap.parse_args()
    S = Sources(args.src, args.redecompiled)
    missing = [S.path(f) for f in (OPS + "GetBattery.java", SFW + FACTORY, RE_DM, RE_WL)
               if not os.path.isfile(S.path(f))]
    if missing:
        print("missing input (see --help for how to create the re-decompiled files):",
              *missing, sep="\n  ", file=sys.stderr)
        return 1
    data = build(S)
    if S.errors:
        print(f"{len(S.errors)} check(s) failed; nothing written:", file=sys.stderr)
        for e in S.errors:
            print("  " + e, file=sys.stderr)
        return 1
    for name, body in (("protocol_spec.json", json.dumps(data, indent=2, ensure_ascii=False) + "\n"),
                       ("PROTOCOL_SPEC.md", render_spec(data) + "\n"), ("QJS_API_IDS.md", render_qjs(data["qjs"]))):
        with open(os.path.join(args.out, name), "w", encoding="utf-8") as fh:
            fh.write(body)
    ops = data["op_inventory"]
    print(f"{S.checked} source snippets verified; {len(ops)} operation classes, "
          f"{sum(bool(o['frames']) for o in ops)} with frames")
    for o in ops:
        for f in o["frames"]:
            if f.get("declared_len") is not None and f["declared_len"] != f["actual_len"]:
                print(f"note: {o['class']}: declared length {f['declared_len']}, actual {f['actual_len']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
