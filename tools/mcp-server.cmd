@echo off
rem mcp-server.cmd - start the ObjMeshLib offline asset/animation audit MCP server.
rem ASCII-ONLY: chcp-independent, and the workspace path itself holds CJK characters.
rem
rem Why a .cmd instead of "objtools.ps1 mcp": the MCP protocol channel is the process stdout.
rem PowerShell sits between the client and the JVM there (it decodes and re-encodes native
rem stdout), which is exactly the class of damage this repo's log plumbing avoids everywhere
rem else. cmd.exe starts java directly, so the client's pipes belong to the JVM.
rem
rem Two steps on purpose:
rem   1. objtools.ps1 prepare  -> compiles tools/src and writes tools/out/mcp-args.txt.
rem      The assembled classpath is ~14 KB, far past cmd.exe's 8191-char command line limit,
rem      so it can only travel as a java @argfile.
rem   2. java @mcp-args.txt    -> the server itself; it stays running until stdin closes.
setlocal
set "HERE=%~dp0"
set "OUT=%HERE%out"

powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%objtools.ps1" prepare 1>&2
if errorlevel 1 (
    echo [mcp-server] prepare failed; see the lines above 1>&2
    exit /b 2
)

if not exist "%OUT%\mcp-java.txt" (
    echo [mcp-server] missing %OUT%\mcp-java.txt 1>&2
    exit /b 2
)
set "JAVAEXE="
set /p JAVAEXE=<"%OUT%\mcp-java.txt"
if not defined JAVAEXE (
    echo [mcp-server] empty %OUT%\mcp-java.txt 1>&2
    exit /b 2
)
if not exist "%JAVAEXE%" (
    echo [mcp-server] java not found at %JAVAEXE% 1>&2
    exit /b 2
)

"%JAVAEXE%" @"%OUT%\mcp-args.txt"
set "RC=%ERRORLEVEL%"
endlocal & exit /b %RC%
