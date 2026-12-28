/*
 * jterm — a Java terminal emulator.
 * Copyright (C) 2026 Mark Moses
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * MSI custom action: puts the installed jterm.jar's modification time back to the one it had
 * when the AOT cache was recorded (docs/superpowers/specs/2026-11-24-startup-aot-cache-design.md,
 * "The MSI and the jar's timestamp").
 *
 * Why: the JVM uses the cache only while the jar's time is exactly the recorded one, and an MSI
 * cabinet keeps file times as *local* time at 2-second resolution. Installed on a machine in
 * another time zone than the build's (or across daylight saving time), the jar's time moves and
 * every start silently runs without the cache.
 *
 * CustomActionData (set by main.wxs): "<path of jterm.jar>|<FILETIME, decimal, UTC>". The action
 * only sets the last-write time of that one file, which the same installation just wrote. It never
 * fails the installation: a jar it can't touch only costs startup speed. Runs deferred,
 * impersonated (the user's own rights) after InstallFiles.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <msi.h>
#include <msiquery.h>
#include <wchar.h>

#define DATA_MAX 2048

static void log_line(MSIHANDLE install, const wchar_t *text)
{
    MSIHANDLE rec = MsiCreateRecord(1);
    if (rec) {
        MsiRecordSetStringW(rec, 0, text);
        MsiProcessMessage(install, INSTALLMESSAGE_INFO, rec);
        MsiCloseHandle(rec);
    }
}

/* Parses a decimal unsigned 64-bit number that fills the whole string. */
static BOOL parse_u64(const wchar_t *s, ULONGLONG *out)
{
    ULONGLONG v = 0;
    if (*s == L'\0') {
        return FALSE;
    }
    for (; *s; s++) {
        if (*s < L'0' || *s > L'9') {
            return FALSE;
        }
        ULONGLONG digit = (ULONGLONG)(*s - L'0');
        if (v > (0xFFFFFFFFFFFFFFFFULL - digit) / 10) {
            return FALSE;
        }
        v = v * 10 + digit;
    }
    *out = v;
    return TRUE;
}

__declspec(dllexport) UINT __stdcall RestoreJarTime(MSIHANDLE install)
{
    wchar_t data[DATA_MAX];
    DWORD len = DATA_MAX;
    if (MsiGetPropertyW(install, L"CustomActionData", data, &len) != ERROR_SUCCESS) {
        log_line(install, L"jterm: RestoreJarTime: no CustomActionData");
        return ERROR_SUCCESS;
    }
    wchar_t *bar = wcsrchr(data, L'|');
    ULONGLONG time;
    if (bar == NULL || bar == data || !parse_u64(bar + 1, &time)) {
        log_line(install, L"jterm: RestoreJarTime: malformed CustomActionData");
        return ERROR_SUCCESS;
    }
    *bar = L'\0';

    /* FILE_WRITE_ATTRIBUTES is all SetFileTime needs; the content is never opened for writing. */
    HANDLE file = CreateFileW(data, FILE_WRITE_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE, NULL,
                              OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (file == INVALID_HANDLE_VALUE) {
        log_line(install, L"jterm: RestoreJarTime: cannot open the jar; startup runs without the AOT cache");
        return ERROR_SUCCESS;
    }
    FILETIME ft;
    ft.dwLowDateTime = (DWORD)(time & 0xFFFFFFFFULL);
    ft.dwHighDateTime = (DWORD)(time >> 32);
    BOOL ok = SetFileTime(file, NULL, NULL, &ft);
    CloseHandle(file);
    log_line(install, ok ? L"jterm: RestoreJarTime: jar time restored"
                         : L"jterm: RestoreJarTime: SetFileTime failed; startup runs without the AOT cache");
    return ERROR_SUCCESS;
}
