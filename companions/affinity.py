"""Выделение физического ядра для локального процесса напарников на Windows."""

import ctypes
import os
from contextlib import contextmanager
from ctypes import wintypes
from dataclasses import dataclass


PROCESSOR_CORE = 0
ERROR_INSUFFICIENT_BUFFER = 122
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
PROCESS_SET_INFORMATION = 0x0200


class AffinityUnavailable(RuntimeError):
    """Машина или текущая маска не позволяют изолировать физическое ядро."""


class GroupAffinity(ctypes.Structure):
    _fields_ = [
        ("mask", ctypes.c_size_t),
        ("group", wintypes.WORD),
        ("reserved", wintypes.WORD * 3),
    ]


class ProcessorCore(ctypes.Structure):
    _fields_ = [
        ("relationship", wintypes.DWORD),
        ("size", wintypes.DWORD),
        ("flags", ctypes.c_ubyte),
        ("efficiency", ctypes.c_ubyte),
        ("reserved", ctypes.c_ubyte * 20),
        ("group_count", wintypes.WORD),
        ("affinity", GroupAffinity),
    ]


@dataclass(frozen=True)
class Placement:
    companion_mask: int
    game_mask: int


def choose(cores: list[int], available: int) -> Placement:
    complete = [core for core in cores if core > 0 and core & available == core]
    if len(complete) < 2:
        raise AffinityUnavailable("Нужны два полностью доступных физических ядра в маске запуска.")
    chosen = complete[-1]
    return Placement(chosen, available & ~chosen)


class WindowsAffinity:
    def __init__(self):
        if os.name != "nt":
            raise AffinityUnavailable("Выделение ядра пилота поддерживается на Windows.")
        if ctypes.sizeof(ctypes.c_size_t) != 8:
            raise AffinityUnavailable("Для чтения масок процессоров требуется 64-разрядный процесс.")
        self.api = ctypes.WinDLL("kernel32", use_last_error=True)
        api = self.api
        api.GetLogicalProcessorInformationEx.argtypes = [ctypes.c_int, ctypes.c_void_p, ctypes.POINTER(wintypes.DWORD)]
        api.GetLogicalProcessorInformationEx.restype = wintypes.BOOL
        api.GetActiveProcessorGroupCount.restype = wintypes.WORD
        api.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        api.OpenProcess.restype = wintypes.HANDLE
        api.GetCurrentProcess.restype = wintypes.HANDLE
        api.CloseHandle.argtypes = [wintypes.HANDLE]
        api.GetProcessAffinityMask.argtypes = [wintypes.HANDLE, ctypes.POINTER(ctypes.c_size_t), ctypes.POINTER(ctypes.c_size_t)]
        api.GetProcessAffinityMask.restype = wintypes.BOOL
        api.SetProcessAffinityMask.argtypes = [wintypes.HANDLE, ctypes.c_size_t]
        api.SetProcessAffinityMask.restype = wintypes.BOOL

    def core_masks(self) -> list[int]:
        if self.api.GetActiveProcessorGroupCount() != 1:
            raise AffinityUnavailable("Пилот поддерживает одну группу процессоров Windows.")
        query = self.api.GetLogicalProcessorInformationEx
        size = wintypes.DWORD()
        if query(PROCESSOR_CORE, None, ctypes.byref(size)) or ctypes.get_last_error() != ERROR_INSUFFICIENT_BUFFER:
            raise ctypes.WinError(ctypes.get_last_error())
        data = ctypes.create_string_buffer(size.value)
        if not query(PROCESSOR_CORE, data, ctypes.byref(size)):
            raise ctypes.WinError(ctypes.get_last_error())
        result = []
        cursor = 0
        record_size = ctypes.sizeof(ProcessorCore)
        while cursor + record_size <= size.value:
            core = ProcessorCore.from_buffer_copy(data, cursor)
            if (core.relationship != PROCESSOR_CORE or core.group_count != 1 or core.affinity.group != 0
                    or core.size < record_size or cursor + core.size > size.value):
                raise AffinityUnavailable("Windows вернула неизвестный формат сведений о ядре.")
            result.append(core.affinity.mask)
            cursor += core.size
        if cursor != size.value:
            raise AffinityUnavailable("Неполная запись топологии Windows.")
        return result

    @contextmanager
    def _process(self, pid, access):
        if pid is None:
            yield self.api.GetCurrentProcess()
            return
        handle = self.api.OpenProcess(access, False, pid)
        if not handle:
            raise ctypes.WinError(ctypes.get_last_error())
        try:
            yield handle
        finally:
            self.api.CloseHandle(handle)

    def mask(self, pid: int | None = None) -> int:
        with self._process(pid, PROCESS_QUERY_LIMITED_INFORMATION) as handle:
            process = ctypes.c_size_t()
            machine = ctypes.c_size_t()
            if not self.api.GetProcessAffinityMask(handle, ctypes.byref(process), ctypes.byref(machine)):
                raise ctypes.WinError(ctypes.get_last_error())
            return process.value

    def set_mask(self, mask: int, pid: int | None = None) -> None:
        with self._process(pid, PROCESS_SET_INFORMATION) as handle:
            if not self.api.SetProcessAffinityMask(handle, mask):
                raise ctypes.WinError(ctypes.get_last_error())

    def placement(self) -> Placement:
        return choose(self.core_masks(), self.mask())
