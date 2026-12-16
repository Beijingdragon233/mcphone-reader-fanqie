# 对比参考实现与 Rust 移植里的常量表，找出抄错的地方
import re
import sys

sys.path.insert(0, r"Y:\mod-手机\mcphone-reader-fanqie\tools")
import fanqie_all as f

rust = open(r"Y:\mod-手机\fanqie-desktop-src\src-tauri\src\appsign.rs", encoding="utf-8").read()


def rust_nums(name):
    m = re.search(r"const\s+" + name + r"\s*:\s*\[.*?\]\s*=\s*\[(.*?)\];", rust, re.S)
    if not m:
        raise SystemExit("missing " + name)
    return [int(x, 0) for x in re.findall(r"0x[0-9a-fA-F]+|\d+", m.group(1))]


def rust_str(name):
    m = re.search(r'const\s+' + name + r'\s*:\s*&str\s*=\s*"([^"]+)"', rust)
    return m.group(1)


pairs = [
    ("BRANCH2_SV", f.BRANCH2_SV),
    ("BRANCH0_IV", f.BRANCH0_IV),
    ("BRANCH0_TT", f.BRANCH0_TT),
    ("BRANCH0_INIT", f.BRANCH0_INIT),
    ("BRANCH0_ROUNDS", [x for row in f.BRANCH0_ROUNDS for x in row]),
    ("AES_CON2", [x for row in f._AES_CON2 for x in row]),
    ("AES_ORDER", [x for row in f._AES_ORDER for x in row]),
    ("AES_INIT_WORD", f._AES_INIT_WORD),
]

for name, py in pairs:
    rs = rust_nums(name)
    if len(rs) != len(py):
        print(f"{name}: 长度不同 rust={len(rs)} py={len(py)}")
        continue
    diffs = [(i, r, p) for i, (r, p) in enumerate(zip(rs, py)) if r != p]
    if diffs:
        print(f"{name}: {len(diffs)} 处不同")
        for i, r, p in diffs[:6]:
            print(f"   [{i}] rust=0x{r:08x} py=0x{p:08x}")
    else:
        print(f"{name}: 一致 ({len(rs)} 项)")

print("SIGN_KEY 一致:", rust_str("MEDUSA_SIGN_KEY_HEX") == f.MEDUSA_SIGN_KEY.hex())
print("AES_KEY  一致:", rust_str("MEDUSA_AES_KEY_HEX") == f.MEDUSA_AES_KEY.hex())
print("AES_IV   一致:", rust_str("MEDUSA_AES_IV_HEX") == f.MEDUSA_AES_IV.hex())
print("SBOX     一致:", rust_str("MEDUSA_SBOX_B64") == f.MEDUSA_SBOX_B64)
print("ORDERS   一致:", rust_str("BRANCH2_ORDERS_HEX") == f.BRANCH2_ORDERS.hex())

