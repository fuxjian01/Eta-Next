#!/usr/bin/env python3
"""校验 libeta_quickjs.so 的 JNI 导出符号能被 Android linker 真正查到。

背景: 包名 io.github.mangi.eta -> com.next.agent.apps 时曾对 .so 做等长
二进制改名 (io_github_mangi_eta 与 com_next_agent_apps 均为 19 字符),
只改了 .dynstr 里的符号名字符串, 没同步 .gnu.hash。nm/readelf 线性扫描
能看到新名字, 但 bionic 按 .gnu.hash 的 bloom filter + chain 查找,
旧哈希会让全部 Java_ 符号查找失败, 运行时抛 UnsatisfiedLinkError:
No implementation found ... tried Java_com_next_agent_apps_...。

用法:
  verify_jni_symbols.py [libeta_quickjs.so]          # 只校验, 失败退出码 1
  verify_jni_symbols.py --fix [libeta_quickjs.so]    # 重算 .gnu.hash 后校验

--fix 仅在现有 dynsym 顺序已按新哈希的 bucket 分组时原地重写
bloom/buckets/chain (本库 nbuckets=1, 恒成立); 否则拒绝并提示用
scripts/build-quickjs-native.ps1 从源码重编。
"""
import struct
import sys
from pathlib import Path

DEFAULT_SO = Path(__file__).resolve().parents[3] / "app/src/main/jniLibs/arm64-v8a/libeta_quickjs.so"


def gnu_hash(name: str) -> int:
    h = 5381
    for c in name.encode():
        h = (h * 33 + c) & 0xFFFFFFFF
    return h


class Elf:
    """只解析本校验需要的 64 位小端 ELF 结构 (dynsym/dynstr/.gnu.hash)。"""

    def __init__(self, data: bytearray):
        self.data = data
        assert data[:4] == b"\x7fELF" and data[4] == 2 and data[5] == 1, "需要 64 位小端 ELF"
        e_shoff = struct.unpack_from("<Q", data, 0x28)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)
        sections = []
        for i in range(e_shnum):
            off = e_shoff + i * e_shentsize
            name, _type = struct.unpack_from("<II", data, off)
            addr, offset, size = struct.unpack_from("<QQQ", data, off + 0x10)
            link = struct.unpack_from("<I", data, off + 0x28)[0]
            entsize = struct.unpack_from("<Q", data, off + 0x38)[0]
            sections.append(dict(name=name, addr=addr, offset=offset, size=size, link=link, entsize=entsize))
        shstr = sections[e_shstrndx]
        for s in sections:
            end = data.index(b"\0", shstr["offset"] + s["name"])
            s["sname"] = data[shstr["offset"] + s["name"]:end].decode()
        self.by_name = {s["sname"]: s for s in sections}
        dynsym, dynstr = self.by_name[".dynsym"], self.by_name[".dynstr"]
        self.symbols = []  # (index, name, value, shndx)
        for i in range(dynsym["size"] // dynsym["entsize"]):
            off = dynsym["offset"] + i * dynsym["entsize"]
            st_name = struct.unpack_from("<I", data, off)[0]
            st_shndx = struct.unpack_from("<H", data, off + 6)[0]
            st_value = struct.unpack_from("<Q", data, off + 8)[0]
            end = data.index(b"\0", dynstr["offset"] + st_name)
            name = data[dynstr["offset"] + st_name:end].decode()
            self.symbols.append((i, name, st_value, st_shndx))
        gh = self.by_name[".gnu.hash"]
        self.gh_off = gh["offset"]
        self.nbuckets, self.symoffset, self.bloom_size, self.bloom_shift = struct.unpack_from(
            "<IIII", data, self.gh_off)
        self.bloom_off = self.gh_off + 16
        self.buckets_off = self.bloom_off + self.bloom_size * 8
        self.chain_off = self.buckets_off + self.nbuckets * 4

    def lookup(self, name: str):
        """模拟 bionic 的 .gnu.hash 查找, 返回符号下标或 None。"""
        h = gnu_hash(name)
        word = struct.unpack_from("<Q", self.data, self.bloom_off + ((h // 64) % self.bloom_size) * 8)[0]
        if not (word >> (h % 64)) & 1 or not (word >> ((h >> self.bloom_shift) % 64)) & 1:
            return None
        idx = struct.unpack_from("<I", self.data, self.buckets_off + (h % self.nbuckets) * 4)[0]
        if idx == 0:
            return None
        while True:
            chain = struct.unpack_from("<I", self.data, self.chain_off + (idx - self.symoffset) * 4)[0]
            if (chain & ~1) == (h & ~1) and self.symbols[idx][1] == name:
                return idx
            if chain & 1:
                return None
            idx += 1

    def fix(self):
        hashed = self.symbols[self.symoffset:]
        buckets = [gnu_hash(name) % self.nbuckets for _, name, _, _ in hashed]
        if buckets != sorted(buckets):
            raise SystemExit("dynsym 未按新哈希 bucket 分组, 无法原地修复; 请从源码重编 .so")
        bloom = [0] * self.bloom_size
        for _, name, _, _ in hashed:
            h = gnu_hash(name)
            bloom[(h // 64) % self.bloom_size] |= (1 << (h % 64)) | (1 << ((h >> self.bloom_shift) % 64))
        for i, word in enumerate(bloom):
            struct.pack_into("<Q", self.data, self.bloom_off + i * 8, word)
        first = {}
        for (idx, name, _, _), bucket in zip(hashed, buckets):
            first.setdefault(bucket, idx)
        for b in range(self.nbuckets):
            struct.pack_into("<I", self.data, self.buckets_off + b * 4, first.get(b, 0))
        for pos, ((idx, name, _, _), bucket) in enumerate(zip(hashed, buckets)):
            last = pos == len(hashed) - 1 or buckets[pos + 1] != bucket
            struct.pack_into("<I", self.data, self.chain_off + (idx - self.symoffset) * 4,
                             (gnu_hash(name) & ~1) | (1 if last else 0))


def main() -> int:
    args = [a for a in sys.argv[1:] if a != "--fix"]
    fix = "--fix" in sys.argv[1:]
    path = Path(args[0]) if args else DEFAULT_SO
    data = bytearray(path.read_bytes())
    elf = Elf(data)
    if fix:
        elf.fix()
        path.write_bytes(data)
        elf = Elf(bytearray(path.read_bytes()))
        print(f"已重算 .gnu.hash: {path}")
    java_syms = [(i, n, v) for i, n, v, shndx in elf.symbols if n.startswith("Java_") and shndx != 0]
    ok = True
    for idx, name, value in java_syms:
        found = elf.lookup(name)
        status = "OK " if found == idx else "FAIL"
        ok &= found == idx
        print(f"[{status}] dynsym[{idx}] {value:#x} {name}")
    if not java_syms:
        print("未找到任何 Java_ 导出符号")
        return 1
    print("全部 JNI 符号可经 .gnu.hash 查到" if ok else "存在查不到的 JNI 符号 (可尝试 --fix)")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
