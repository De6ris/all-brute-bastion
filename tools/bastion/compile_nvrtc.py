import argparse
import ctypes
from pathlib import Path


def compile_kernel(library, output, max_registers):
    compiler = ctypes.CDLL(str(library))
    p = ctypes.c_void_p
    s = ctypes.c_char_p
    i = ctypes.c_int
    size = ctypes.c_size_t
    signatures = {
        "nvrtcGetErrorString": (s, i),
        "nvrtcCreateProgram": (i, ctypes.POINTER(p), s, s, i, ctypes.POINTER(s), ctypes.POINTER(s)),
        "nvrtcCompileProgram": (i, p, i, ctypes.POINTER(s)),
        "nvrtcGetProgramLogSize": (i, p, ctypes.POINTER(size)),
        "nvrtcGetProgramLog": (i, p, p),
        "nvrtcGetCUBINSize": (i, p, ctypes.POINTER(size)),
        "nvrtcGetCUBIN": (i, p, p),
        "nvrtcDestroyProgram": (i, ctypes.POINTER(p)),
    }
    for name, (result, *arguments) in signatures.items():
        method = getattr(compiler, name)
        method.restype = result
        method.argtypes = arguments

    def check(result):
        if result:
            raise RuntimeError(compiler.nvrtcGetErrorString(result).decode())

    here = Path(__file__).resolve().parent
    source = b'#include "bastion_prefix_kernel.h"\n' + b"\n".join(
        f"template __global__ void screenBastions<{n}>(const prefix::Tables*, prefix::u64, "
        "unsigned, int, int, bool, unsigned*, unsigned*);".encode()
        for n in (8, 16, 24)
    )
    names = (s * 2)(b"bastion_prefix_kernel.h", b"bastion_prefix.h")
    contents = (s * 2)(*((here / name.decode()).read_bytes() for name in names))
    flags = [b"--gpu-architecture=sm_89", b"--std=c++17", b"--ptxas-options=-v", b"--no-cache"]
    if max_registers:
        flags.append(f"--maxrregcount={max_registers}".encode())
    options = (s * len(flags))(*flags)
    program = p()
    check(compiler.nvrtcCreateProgram(ctypes.byref(program), source, b"bastion_test.cu", 2, contents, names))
    try:
        status = compiler.nvrtcCompileProgram(program, len(options), options)
        length = size()
        check(compiler.nvrtcGetProgramLogSize(program, ctypes.byref(length)))
        log = ctypes.create_string_buffer(length.value)
        check(compiler.nvrtcGetProgramLog(program, log))
        print(log.value.decode(errors="replace"), end="")
        check(status)
        check(compiler.nvrtcGetCUBINSize(program, ctypes.byref(length)))
        binary = ctypes.create_string_buffer(length.value)
        check(compiler.nvrtcGetCUBIN(program, binary))
        output.write_bytes(binary.raw)
        print(f"Compiled {length.value} bytes for sm_89")
    finally:
        check(compiler.nvrtcDestroyProgram(ctypes.byref(program)))


if __name__ == "__main__":
    import os

    parser = argparse.ArgumentParser()
    parser.add_argument("library", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--max-registers", type=int)
    args = parser.parse_args()
    library = args.library.resolve()
    if os.name == "nt":
        os.environ["PATH"] = str(library.parent) + os.pathsep + os.environ["PATH"]
        with os.add_dll_directory(str(library.parent)):
            compile_kernel(library, args.output, args.max_registers)
    else:
        compile_kernel(library, args.output, args.max_registers)
