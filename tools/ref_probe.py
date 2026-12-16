# 用参考实现 fanqie_all.py 复算向量，并打印中间量，用来定位移植偏差
import json
import sys

sys.path.insert(0, r"Y:\mod-手机\mcphone-reader-fanqie\tools")
import fanqie_all as f

vectors = json.load(open(r"Y:\mod-手机\mcphone-reader-fanqie\common\src\test\resources\appsign_vectors.json", encoding="utf-8"))
v = vectors[0]
query = v["query"]
khronos = int(v["now"]) // 1000
device_id = "2196144468530720"
version_name = "6.1.7.32"

entropy = {
    "EnvLaunch": 107,
    "EnvPID": 11234,
    "NowSecs": khronos,
    "MessageRandom": 0x9A3B1C2D,
    "Random": 0x12345678,
    "PackedRandom": 0xDEADBEEF,
    "GorgonRandom": 0xBEEF,
    "HeliosRandom": 0xCAFEBEEF,
}

raw_url = "https://reading.snssdk.com/reading/x?" + query
got = f.assemble_medusa(raw_url, None, False, khronos, device_id, version_name, entropy)
print("medusa match vector:", got == v["headers"]["x-medusa"])

# 复算中间量
body_md5 = bytes(16)
query_sm3 = f.sm3(query.encode("utf-8"))
ts = f.le32(khronos)
qbt = f.hash_f13(query_sm3, body_md5, ts, khronos)
check = (((query_sm3[0] & 63) << 14) | 0x18000001 | ((qbt[0] & 63) << 8)) & f.MASK32
print("qbt      =", qbt.hex())
print("check    =", f.le32(check).hex())
h, seed = f._key_hash(f.MEDUSA_SIGN_KEY, 0x12345678)
print("h        =", h.hex())
print("seed     =", seed.hex())
print("sbox_len =", len(f.MEDUSA_SBOX))
print("sm3(abc) =", f.sm3(b"abc").hex())
print("sm3(abcd*16) =", f.sm3(b"abcd" * 16).hex())
