#!/usr/bin/env python3
"""
Compile textual LLVM IR (.ll) to a native ELF object file (.o) using the
system's libLLVM shared library via LLVM-C API (with verification and
LLVM's PassBuilder optimization pipeline).
"""

import argparse
import ctypes
import glob
import os
import sys


def find_libllvm():
    candidates = [
        "/usr/lib/x86_64-linux-gnu/libLLVM-20.so",
        "/usr/lib/x86_64-linux-gnu/libLLVM-19.so",
        "/usr/lib/x86_64-linux-gnu/libLLVM-18.so",
    ]
    candidates += sorted(
        glob.glob("/usr/lib/x86_64-linux-gnu/libLLVM*.so*"), reverse=True
    )
    candidates += sorted(
        glob.glob("/usr/lib/llvm-*/lib/libLLVM*.so*"), reverse=True
    )
    for path in candidates:
        if os.path.exists(path):
            try:
                return ctypes.CDLL(path)
            except OSError:
                continue
    raise RuntimeError("Could not find a usable libLLVM shared library")


def compile_ll_to_obj(ll_path, obj_path, opt_level="O2"):
    lib = find_libllvm()

    lib.LLVMInitializeX86TargetInfo()
    lib.LLVMInitializeX86Target()
    lib.LLVMInitializeX86TargetMC()
    lib.LLVMInitializeX86AsmPrinter()

    lib.LLVMContextCreate.restype = ctypes.c_void_p
    lib.LLVMContextDispose.argtypes = [ctypes.c_void_p]
    lib.LLVMCreateMemoryBufferWithMemoryRangeCopy.argtypes = [
        ctypes.c_char_p,
        ctypes.c_size_t,
        ctypes.c_char_p,
    ]
    lib.LLVMCreateMemoryBufferWithMemoryRangeCopy.restype = ctypes.c_void_p
    lib.LLVMParseIRInContext.argtypes = [
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.POINTER(ctypes.c_void_p),
        ctypes.POINTER(ctypes.c_char_p),
    ]
    lib.LLVMParseIRInContext.restype = ctypes.c_int
    lib.LLVMVerifyModule.argtypes = [
        ctypes.c_void_p,
        ctypes.c_int,
        ctypes.POINTER(ctypes.c_char_p),
    ]
    lib.LLVMVerifyModule.restype = ctypes.c_int
    lib.LLVMGetDefaultTargetTriple.restype = ctypes.c_void_p
    lib.LLVMGetTargetFromTriple.argtypes = [
        ctypes.c_void_p,
        ctypes.POINTER(ctypes.c_void_p),
        ctypes.POINTER(ctypes.c_char_p),
    ]
    lib.LLVMGetTargetFromTriple.restype = ctypes.c_int
    lib.LLVMCreateTargetMachine.argtypes = [
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.c_char_p,
        ctypes.c_char_p,
        ctypes.c_int,
        ctypes.c_int,
        ctypes.c_int,
    ]
    lib.LLVMCreateTargetMachine.restype = ctypes.c_void_p
    lib.LLVMCreatePassBuilderOptions.restype = ctypes.c_void_p
    lib.LLVMRunPasses.argtypes = [
        ctypes.c_void_p,
        ctypes.c_char_p,
        ctypes.c_void_p,
        ctypes.c_void_p,
    ]
    lib.LLVMRunPasses.restype = ctypes.c_void_p
    lib.LLVMGetErrorMessage.argtypes = [ctypes.c_void_p]
    lib.LLVMGetErrorMessage.restype = ctypes.c_char_p
    lib.LLVMDisposePassBuilderOptions.argtypes = [ctypes.c_void_p]
    lib.LLVMTargetMachineEmitToFile.argtypes = [
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.c_char_p,
        ctypes.c_int,
        ctypes.POINTER(ctypes.c_char_p),
    ]
    lib.LLVMTargetMachineEmitToFile.restype = ctypes.c_int
    lib.LLVMDisposeTargetMachine.argtypes = [ctypes.c_void_p]
    lib.LLVMDisposeModule.argtypes = [ctypes.c_void_p]
    lib.LLVMDisposeMessage.argtypes = [ctypes.c_void_p]

    with open(ll_path, "rb") as f:
        ir_bytes = f.read()

    ctx = lib.LLVMContextCreate()
    try:
        buf = lib.LLVMCreateMemoryBufferWithMemoryRangeCopy(
            ir_bytes, len(ir_bytes), os.path.basename(ll_path).encode("utf-8")
        )
        mod = ctypes.c_void_p()
        err = ctypes.c_char_p()
        if lib.LLVMParseIRInContext(ctx, buf, ctypes.byref(mod), ctypes.byref(err)) != 0:
            msg = err.value.decode("utf-8", errors="replace") if err.value else "unknown parse error"
            raise RuntimeError(f"LLVM IR parse error:\n{msg}")

        try:
            # 2 == LLVMReturnStatusAction
            if lib.LLVMVerifyModule(mod, 2, ctypes.byref(err)) != 0:
                msg = err.value.decode("utf-8", errors="replace") if err.value else "unknown verify error"
                raise RuntimeError(f"LLVM IR verification error:\n{msg}")

            triple = lib.LLVMGetDefaultTargetTriple()
            target = ctypes.c_void_p()
            if lib.LLVMGetTargetFromTriple(triple, ctypes.byref(target), ctypes.byref(err)) != 0:
                msg = err.value.decode("utf-8", errors="replace") if err.value else "unknown target error"
                raise RuntimeError(f"LLVM target lookup error:\n{msg}")

            opt_map = {"O0": 0, "O1": 1, "O2": 2, "O3": 3}
            cg_opt = opt_map.get(opt_level, 2)
            # RelocMode=2 (PIC), CodeModel=0 (Default)
            tm = lib.LLVMCreateTargetMachine(target, triple, b"generic", b"", cg_opt, 2, 0)
            try:
                passes = f"default<{opt_level}>".encode("ascii") if opt_level != "O0" else b"mem2reg"
                opts = lib.LLVMCreatePassBuilderOptions()
                try:
                    pass_err = lib.LLVMRunPasses(mod, passes, tm, opts)
                    if pass_err:
                        msg = lib.LLVMGetErrorMessage(pass_err)
                        raise RuntimeError(f"LLVM optimization pass error: {msg}")
                finally:
                    lib.LLVMDisposePassBuilderOptions(opts)

                # FileType=1 (LLVMObjectFile)
                if lib.LLVMTargetMachineEmitToFile(
                    tm, mod, obj_path.encode("utf-8"), 1, ctypes.byref(err)
                ) != 0:
                    msg = err.value.decode("utf-8", errors="replace") if err.value else "unknown emit error"
                    raise RuntimeError(f"LLVM object emit error:\n{msg}")
            finally:
                lib.LLVMDisposeTargetMachine(tm)
                lib.LLVMDisposeMessage(triple)
        finally:
            lib.LLVMDisposeModule(mod)
    finally:
        lib.LLVMContextDispose(ctx)


def main():
    parser = argparse.ArgumentParser(description="Compile LLVM IR (.ll) to native object (.o)")
    parser.add_argument("ll_path")
    parser.add_argument("obj_path")
    parser.add_argument("--opt", default="O2", choices=["O0", "O1", "O2", "O3"])
    args = parser.parse_args()
    compile_ll_to_obj(args.ll_path, args.obj_path, args.opt)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(str(exc), file=sys.stderr)
        sys.exit(1)
