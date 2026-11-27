param(
    [string]$KtRoot = 'C:\hkt',
    [switch]$DryRun,
    [switch]$JavaProbe
)
# Verification of the sparse-reset detour path search and of the runner key parcelSubmitOrder
# (2026-11-27): waits until the sim PC is idle, then runs short 1c arms in sequence (prepare + run,
# one retry after a crash). Derived from kt_chain.ps1. Started detached via WMI. ASCII only.
# Never touches C:\lv2.
# -DryRun: no java, no waiting for idle; fake arms of 3 s, arm 2 fails once; own folders.
$ErrorActionPreference = 'Stop'
$simDir = Join-Path $KtRoot 'hagrid\simulation'
$workDir = Join-Path $KtRoot 'vf'
if ($DryRun) { $workDir = Join-Path $KtRoot 'vf_dry' }
if ($JavaProbe) { $workDir = Join-Path $KtRoot 'vf_probe' }
$chainLog = Join-Path $workDir 'vf_chain.log'
$lockDir = Join-Path $workDir 'lock'
$jarRel = 'target\hagrid-1.0-SNAPSHOT.jar'
$bgDir = 'C:\Users\Simrechner\hagrid-tools\vspbg\bg-run'
$outRoot = Join-Path $simDir 'hagrid-matsim-output'
$prepRoot = Join-Path $simDir 'hagrid-output'
if ($DryRun) {
    $outRoot = Join-Path $workDir 'fake-matsim-output'
    $prepRoot = Join-Path $workDir 'fake-output'
}

function Write-ChainLine([string]$text) {
    $stamp = Get-Date -Format 'yyyy-MM-dd HH:mm:ss'
    for ($tryNo = 0; $tryNo -lt 5; $tryNo++) {
        try {
            Add-Content -LiteralPath $chainLog -Value ($stamp + ' ' + $text) -Encoding Ascii -ErrorAction Stop
            return
        } catch { Start-Sleep -Milliseconds 400 }
    }
}

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class PTKT {
  [StructLayout(LayoutKind.Sequential)]
  public struct STATE { public uint Version; public uint ControlMask; public uint StateMask; }
  [DllImport("kernel32.dll", SetLastError=true)]
  public static extern bool SetProcessInformation(IntPtr h, int cls, ref STATE s, uint size);
  [DllImport("kernel32.dll", SetLastError=true)]
  public static extern IntPtr OpenProcess(uint access, bool inherit, int procId);
  [DllImport("kernel32.dll", SetLastError=true)]
  public static extern bool CloseHandle(IntPtr h);
  public static string OptOut(int procId) {
    IntPtr h = OpenProcess(0x0200 | 0x1000, false, procId);
    if (h == IntPtr.Zero) return "OpenProcess failed " + Marshal.GetLastWin32Error();
    STATE s = new STATE(); s.Version = 1; s.ControlMask = 1; s.StateMask = 0;
    bool ok = SetProcessInformation(h, 4, ref s, (uint)Marshal.SizeOf(s));
    string res = ok ? "ok" : ("SetProcessInformation failed " + Marshal.GetLastWin32Error());
    CloseHandle(h);
    return res;
  }
}
"@

function Get-JavaExe {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        return (Join-Path $env:JAVA_HOME 'bin\java.exe')
    }
    $found = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($found) { return $found.Source }
    return $null
}

# One java step (prepare or run). Returns the exit code. Opts the process out of EcoQoS and
# sets priority Normal right after the start (a detached start may inherit BelowNormal + EcoQoS).
function Invoke-JavaStep([string]$javaExe, [string]$argLine, [string]$outFile, [string]$errFile, [string]$label) {
    if ($DryRun) {
        Start-Sleep -Seconds 3
        Set-Content -LiteralPath $outFile -Value ('FAKE ' + $label + ' :: ' + $argLine) -Encoding Ascii
        return 0
    }
    $javaProc = Start-Process -FilePath $javaExe -ArgumentList $argLine -WorkingDirectory $simDir `
        -RedirectStandardOutput $outFile -RedirectStandardError $errFile -WindowStyle Hidden -PassThru
    $null = $javaProc.Handle
    $ecoRes = [PTKT]::OptOut($javaProc.Id)
    $prioText = 'n/a'
    try { $javaProc.PriorityClass = 'Normal'; $prioText = [string]$javaProc.PriorityClass } catch { $prioText = 'set failed' }
    Write-ChainLine ('  ' + $label + ' java pid ' + $javaProc.Id + ' eco opt-out: ' + $ecoRes + ' priority: ' + $prioText)
    $javaProc.WaitForExit()
    return $javaProc.ExitCode
}

function Test-SimBusy {
    $javaCount = @(Get-Process java -ErrorAction SilentlyContinue).Count
    $taskCount = @(Get-ScheduledTask -ErrorAction SilentlyContinue | Where-Object { $_.TaskName -like 'HAGRID*' -and $_.State -eq 'Running' }).Count
    return (($javaCount + $taskCount) -gt 0)
}

function Rename-ToCrash([string]$dirPath) {
    if (-not (Test-Path -LiteralPath $dirPath)) { return $true }
    $crashPath = $dirPath + '_CRASH1'
    if (Test-Path -LiteralPath $crashPath) { return $false }
    try { Rename-Item -LiteralPath $dirPath -NewName (Split-Path $crashPath -Leaf) -ErrorAction Stop; return $true } catch { return $false }
}

# tag, seed, iterations, submit order (key parcelSubmitOrder), native path search, flight recorder
$armList = @(
    # sparse search, sweep: same results as kt_sweep_s1337 (old jar, probe) expected
    @{ Tag = 'vf_sparse_s1337'; Seed = 1337; Iter = 12; Order = 'sweep';  Native = $false },
    # native search on the new jar: same results again, timing reference back to back
    @{ Tag = 'vf_native_s1337'; Seed = 1337; Iter = 12; Order = 'sweep';  Native = $true },
    # sparse search with a Flight Recorder profile
    @{ Tag = 'vf_jfr_s1337';    Seed = 1337; Iter = 12; Order = 'sweep';  Native = $false; Jfr = $true },
    # key absent (random): same results as kt_ref_s1337 (old jar, no probe) expected
    @{ Tag = 'vf_ref_s1337';    Seed = 1337; Iter = 12; Order = 'random'; Native = $false }
)

function Get-ArmSpec([hashtable]$arm) {
    return ('concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=' + $arm.Iter + ',jspritIter=100,writeDashboard=false,chiThreshold=900,openDepots=all,seed=' + $arm.Seed + ',drtThreads=12,ptBus=true,drtFare=A,parcelFareExempt=true,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,chiGateForm=marginal,depotLoading=additive,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=' + $bgDir + ',fixFreezeLinks=true,rebalancingDepotZones=true,drtEnforceRideCap=true' + $(if ($arm.Order -ne 'random') { ',parcelSubmitOrder=' + $arm.Order } else { '' }) + ',tag=' + $arm.Tag)
}

function Invoke-Arm([hashtable]$arm, [string]$javaExe) {
    $tagName = $arm.Tag
    $spec = Get-ArmSpec $arm
    $common = '@vmargs_lausitz.txt -Dhagrid.pipeline.root=.'
    if ($arm.Native) { $common = $common + ' -Dhagrid.drt.nativePathSearch=true' }
    $iterCount = [int]$arm.Iter
    $wantSweep = ($arm.Order -eq 'sweep')
    $runDir = Join-Path $outRoot ('DRT_SHAREDUSE_13052025_' + $tagName + '_iter' + $iterCount + '_jsprit100')
    $prepDir = Join-Path $prepRoot ('DRT_SHAREDUSE_13052025_' + $tagName)
    for ($attempt = 1; $attempt -le 2; $attempt++) {
        $logBase = Join-Path $workDir ($tagName + '_a' + $attempt)
        Write-ChainLine ('ARM ' + $tagName + ' START attempt ' + $attempt + ' order=' + $arm.Order + ' native=' + [bool]$arm.Native + ' iter=' + $iterCount + ' seed=' + $arm.Seed)
        $rcPrep = Invoke-JavaStep $javaExe ($common + ' -cp ' + $jarRel + ' hagrid.lausitz.drt.PrepareLausitzDrtInputs "' + $spec + '"') ($logBase + '_prepare.out.log') ($logBase + '_prepare.err.log') 'prepare'
        $probeSeen = $false
        $personLine = ''
        if (-not $DryRun) {
            $prepText = @(Get-Content -LiteralPath ($logBase + '_prepare.out.log') -ErrorAction SilentlyContinue) + @(Get-Content -LiteralPath ($logBase + '_prepare.err.log') -ErrorAction SilentlyContinue)
            $probeSeen = [bool](@($prepText | Where-Object { $_ -match 'parcelSubmitOrder=sweep - \d+ sub-loads re-timed' }).Count)
            $personLine = [string](@($prepText | Where-Object { $_ -match 'ParcelAgentGenerator: \d+ parcel-persons' }) | Select-Object -Last 1)
            $personLine = $personLine -replace '^.*ParcelAgentGenerator: ', ''
        } else { $probeSeen = $wantSweep }
        Write-ChainLine ('  prepare exit ' + $rcPrep + ' ; sweep line seen: ' + $probeSeen + ' (expected ' + $wantSweep + ') ; ' + $personLine)
        $ok = ($rcPrep -eq 0)
        if ($ok -and ($probeSeen -ne $wantSweep)) {
            Write-ChainLine ('ARM ' + $tagName + ' FAILED - sweep line does not match the arm, no simulation')
            return
        }
        if ($ok) {
            $runOpts = $common
            $jfrFile = Join-Path $workDir ($tagName + '_a' + $attempt + '.jfr')
            if ($arm.Jfr) { $runOpts = $common + ' -XX:StartFlightRecording=settings=profile,dumponexit=true,filename=' + $jfrFile }
            $rcRun = Invoke-JavaStep $javaExe ($runOpts + ' -jar ' + $jarRel + ' "' + $spec + '"') ($logBase + '_run.out.log') ($logBase + '_run.err.log') 'run'
            if ($arm.Jfr -and (-not $DryRun) -and (Test-Path -LiteralPath $jfrFile)) {
                $jfrExe = Join-Path (Split-Path $javaExe -Parent) 'jfr.exe'
                $ErrorActionPreference = 'Continue'   # function scope only: jfr writes to stderr
                foreach ($viewName in 'hot-methods', 'gc', 'thread-cpu-load') {
                    try {
                        & $jfrExe view --width 220 $viewName $jfrFile 2>&1 | Out-File -LiteralPath ($logBase + '_jfr_' + $viewName + '.txt') -Encoding ascii
                    } catch { Write-ChainLine ('  jfr view ' + $viewName + ' failed: ' + $_.Exception.Message) }
                }
                Write-ChainLine ('  jfr file ' + (Get-Item -LiteralPath $jfrFile).Length + ' bytes, views written')
            }
            if ($DryRun) {
                New-Item -ItemType Directory -Force -Path $runDir | Out-Null
                if ($tagName -eq 'vf_native_s1337' -and $attempt -eq 1) { $rcRun = 1 }
                else { Set-Content -LiteralPath (Join-Path $runDir 'x.drt_customer_stats_drt.csv') -Value (0..($iterCount + 1)) -Encoding Ascii }
            }
            if (-not $DryRun) {
                $runText = @(Get-Content -LiteralPath ($logBase + '_run.out.log') -ErrorAction SilentlyContinue) + @(Get-Content -LiteralPath ($logBase + '_run.err.log') -ErrorAction SilentlyContinue)
                $sparseLines = @($runText | Where-Object { $_ -match 'sparse-reset detour path search on 1 DRT mode' }).Count
                $nativeLines = @($runText | Where-Object { $_ -match 'native detour path search' }).Count
                Write-ChainLine ('  path search log lines: sparse ' + $sparseLines + ' , native ' + $nativeLines + ' (arm native=' + [bool]$arm.Native + ')')
            }
            $statFile = @(Get-ChildItem -LiteralPath $runDir -Filter '*drt_customer_stats_drt.csv' -ErrorAction SilentlyContinue) | Select-Object -First 1
            $statLines = 0
            if ($statFile) { $statLines = @(Get-Content -LiteralPath $statFile.FullName).Count }
            $complete = ($statLines -ge ($iterCount + 2))
            Write-ChainLine ('  run exit ' + $rcRun + ' ; customer stats lines ' + $statLines + ' (complete needs ' + ($iterCount + 2) + ')')
            if ($rcRun -eq 0 -and $complete) { Write-ChainLine ('ARM ' + $tagName + ' OK attempt ' + $attempt); return }
            $ok = $false
        }
        if ($attempt -eq 2) { Write-ChainLine ('ARM ' + $tagName + ' FAILED - attempt 2 failed too'); return }
        $renRun = Rename-ToCrash $runDir
        $renPrep = Rename-ToCrash $prepDir
        if (-not ($renRun -and $renPrep)) { Write-ChainLine ('ARM ' + $tagName + ' FAILED - no retry, rename to _CRASH1 failed'); return }
        Write-ChainLine ('ARM ' + $tagName + ' RETRY after failure')
    }
}

New-Item -ItemType Directory -Force -Path $workDir | Out-Null
if ($JavaProbe) {
    # real start of java through the same launcher (redirects, EcoQoS opt-out, priority), 2 s
    Write-ChainLine ('JAVA PROBE own pid ' + $PID + ' ; sim busy right now: ' + (Test-SimBusy))
    $probeRc = Invoke-JavaStep (Get-JavaExe) '-Xmx256m -version' (Join-Path $workDir 'probe.out.log') (Join-Path $workDir 'probe.err.log') 'probe'
    Write-ChainLine ('JAVA PROBE exit ' + $probeRc + ' ; version line: ' + [string](@(Get-Content (Join-Path $workDir 'probe.err.log') -ErrorAction SilentlyContinue) | Select-Object -First 1))
    exit 0
}
try { New-Item -ItemType Directory -Path $lockDir -ErrorAction Stop | Out-Null }
catch { Write-ChainLine 'ABORT: lock exists, another chain instance is active or died'; exit 1 }
try {
    Write-ChainLine ('VF CHAIN START own pid ' + $PID + ' dryRun=' + [bool]$DryRun + ' root=' + $KtRoot)
    $javaExe = Get-JavaExe
    if (-not $DryRun) {
        if (-not $javaExe) { Write-ChainLine 'ABORT: no java.exe'; exit 1 }
        foreach ($need in (Join-Path $simDir $jarRel), (Join-Path $simDir 'vmargs_lausitz.txt'), (Join-Path $simDir 'input\README.md'), (Join-Path $bgDir 'background_nce.xml.gz')) {
            if (-not (Test-Path -LiteralPath $need)) { Write-ChainLine ('ABORT: missing ' + $need); exit 1 }
        }
        foreach ($arm in $armList) {
            foreach ($stale in (Join-Path $outRoot ('DRT_SHAREDUSE_13052025_' + $arm.Tag + '_iter' + $arm.Iter + '_jsprit100')), (Join-Path $prepRoot ('DRT_SHAREDUSE_13052025_' + $arm.Tag))) {
                if (Test-Path -LiteralPath $stale) { Write-ChainLine ('ABORT: exists already ' + $stale); exit 1 }
            }
        }
        New-Item -ItemType Directory -Force -Path (Join-Path $simDir 'hagrid-output\logs\jvm') | Out-Null
        Write-ChainLine ('java ' + $javaExe + ' ; jar sha256 ' + (Get-FileHash (Join-Path $simDir $jarRel) -Algorithm SHA256).Hash)
        # wait until idle: no java and no running HAGRID task for 10 checks in a row (60 s apart)
        $quiet = 0
        $checks = 0
        $deadline = (Get-Date).AddHours(14)
        while ($quiet -lt 10) {
            if ((Get-Date) -gt $deadline) { Write-ChainLine 'ABORT: sim PC not idle within 14 h'; exit 1 }
            if (Test-SimBusy) { $quiet = 0 } else { $quiet++ }
            $checks++
            if (($checks % 20) -eq 0) { Write-ChainLine ('waiting for idle, check ' + $checks + ', quiet in a row ' + $quiet) }
            Start-Sleep -Seconds 60
        }
        Write-ChainLine 'sim PC idle, starting arms'
    }
    foreach ($arm in $armList) { Invoke-Arm $arm $javaExe }
    Write-ChainLine 'VF CHAIN END'
} catch {
    Write-ChainLine ('VF CHAIN ERROR ' + $_.Exception.Message)
} finally {
    Remove-Item -LiteralPath $lockDir -Force -ErrorAction SilentlyContinue
}
