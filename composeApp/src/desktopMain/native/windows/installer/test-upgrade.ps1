param([Parameter(Mandatory)][string]$Msi)

$ErrorActionPreference = 'Stop'
$subkey = 'SOFTWARE\Nuvio Media\Nuvio'
$registry = "HKLM:\$subkey"
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or (Test-Path -LiteralPath $registry)) {
    throw 'This test requires a clean GitHub-hosted Windows runner.'
}

$root = Join-Path $env:RUNNER_TEMP "MSI test $([guid]::NewGuid())"
$inputDir = New-Item -ItemType Directory -Path "$root\input"
$target = "$root\Program Files\Nuvio"
$cleanup = 'RM_RF48431AECBD69377EA800D62616352F20'
$upgradeCode = '395990ee-9b8a-3548-922c-e7a23a495b8d'

function Invoke-Installer($Operation, $Package, $Name, $Destination = '', $Expected = 0) {
    $log = "$root\$Name.log"
    $arguments = @($Operation, "`"$Package`"", '/qn', '/norestart', '/l*v', "`"$log`"")
    if ($Destination) { $arguments += "INSTALLDIR=`"$Destination`"" }
    $process = Start-Process msiexec.exe -ArgumentList $arguments -PassThru -Wait
    if ($process.ExitCode -ne $Expected) {
        Get-Content -LiteralPath $log -Tail 100
        throw "$Name returned $($process.ExitCode), expected $Expected"
    }
    Write-Host "$Name returned the expected exit code $Expected"
}

function Assert-Preserved($Files) {
    foreach ($file in $Files) {
        if ([IO.File]::ReadAllText($file) -cne 'keep') { throw "Changed unrelated file $file" }
    }
}

function Assert-UrlHandlers($Expected) {
    foreach ($scheme in 'nuvio', 'stremio') {
        $class = "HKLM:\SOFTWARE\Classes\$scheme"
        $command = if (Test-Path -LiteralPath $class) { (Get-Item -LiteralPath "$class\shell\open\command").GetValue('') }
        if ($command -cne $Expected) { throw "Unexpected $scheme link handler: $command" }
        if ($Expected -and (Get-Item -LiteralPath $class).GetValue('URL Protocol') -cne '') {
            throw "$scheme is not registered as a URL protocol"
        }
    }
}

function Test-BlockedUpgrade($Version) {
    $key = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey(
        "$subkey\$Version",
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [Security.AccessControl.RegistryRights]'ReadKey, ChangePermissions'
    )
    if (!$key) { throw "Missing legacy registry key for $Version" }
    try {
        $acl = $key.GetAccessControl()
        $original = $acl.GetSecurityDescriptorBinaryForm()
        $everyone = [Security.Principal.SecurityIdentifier]::new('S-1-1-0')
        $acl.AddAccessRule([Security.AccessControl.RegistryAccessRule]::new($everyone, 'SetValue', 'Deny'))
        $key.SetAccessControl($acl)
        try {
            Invoke-Installer /i $Msi "blocked-$Version" $target 1603
            if (!(Select-String -LiteralPath "$root\blocked-$Version.log" -SimpleMatch 'Setup stopped to protect your files' -Quiet)) {
                throw 'Upgrade failed without reporting the cleanup guard error'
            }
        } finally {
            $acl.SetSecurityDescriptorBinaryForm($original, [Security.AccessControl.AccessControlSections]::Access)
            $key.SetAccessControl($acl)
        }
    } finally {
        $key.Dispose()
    }
}

function Get-Shortcuts {
    @(
        Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) 'Nuvio.lnk'
        Join-Path ([Environment]::GetFolderPath('CommonPrograms')) 'Nuvio\Nuvio.lnk'
    ) | Where-Object { Test-Path -LiteralPath $_ }
}

$shell = New-Object -ComObject WScript.Shell
$icon = "$root\icons\chosen.ico"
New-Item -ItemType Directory -Path "$root\icons" | Out-Null
Copy-Item "$PSScriptRoot\..\..\..\resources\icons\app-icon-gold-transparent.ico" $icon

& jar --create --file "$inputDir\legacy.jar" -C $PSScriptRoot upgrade.cpp
if ($LASTEXITCODE) { throw 'Could not create fixture JAR' }

foreach ($version in '1.1.1', '1.1.44') {
    & jpackage --type msi --input $inputDir.FullName --dest $root --name Nuvio --vendor 'Nuvio Media' `
        --app-version $version --main-jar legacy.jar --main-class Legacy --add-modules java.base `
        --win-upgrade-uuid $upgradeCode --win-dir-chooser --win-shortcut --win-menu --win-menu-group Nuvio
    if ($LASTEXITCODE) { throw "Could not create legacy $version fixture" }

    $previous = if ($version -eq '1.1.1') { $target } else { "$root\Software" }
    Invoke-Installer /i "$root\Nuvio-$version.msi" "install-$version" $previous
    $saved = Get-ItemPropertyValue -LiteralPath "$registry\$version" -Name $cleanup
    if ($saved.TrimEnd('\') -ne $previous -or !(Test-Path "$previous\app\legacy.jar")) {
        throw 'Legacy installer did not register the expected recursive cleanup path'
    }

    $shortcuts = @(Get-Shortcuts)
    if ($shortcuts.Count -ne 2) { throw "Expected 2 shortcuts from $version, got $($shortcuts.Count)" }
    foreach ($path in $shortcuts) {
        $shortcut = $shell.CreateShortcut($path)
        $shortcut.IconLocation = "$icon,0"
        $shortcut.Save()
    }

    $outside = New-Item -ItemType Directory -Path "$root\outside-$version"
    New-Item -ItemType Junction -Path "$previous\link-$version" -Target $outside.FullName | Out-Null
    $steamLog = "$previous\logs\appinfo_log.txt"
    $files = @("$previous\unrelated.txt", $steamLog, "$previous\steamapps\game.bin", "$outside\save.dat")
    foreach ($file in $files) {
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($file)) | Out-Null
        [IO.File]::WriteAllText($file, 'keep')
    }

    Invoke-Installer /i $Msi "reject-$version" "$root\Software" 1603
    Assert-Preserved $files
    if (!(Test-Path "$previous\app\legacy.jar")) { throw 'Rejected upgrade removed the old installation' }

    Test-BlockedUpgrade $version
    Assert-Preserved $files
    if (!(Test-Path "$previous\app\legacy.jar")) { throw 'Failed guard removed the old installation' }

    $lock = [IO.File]::Open($steamLog, 'Open', 'Read', 'None')
    try {
        Invoke-Installer /i $Msi "upgrade-$version" $target
    } finally {
        $lock.Dispose()
    }
    Assert-Preserved $files
    if (Get-ChildItem -LiteralPath $registry | Where-Object { $_.Property -contains $cleanup }) {
        throw 'Upgrade left a recursive cleanup path registered'
    }
    if ((Test-Path "$previous\app\legacy.jar") -or !(Test-Path "$target\Nuvio.exe")) {
        throw 'Upgrade did not replace the previous application'
    }
    Assert-UrlHandlers "`"$target\Nuvio.exe`" `"%1`""
    $shortcuts = @(Get-Shortcuts)
    if ($shortcuts.Count -ne 2) { throw "Expected 2 shortcuts after the upgrade, got $($shortcuts.Count)" }
    foreach ($path in $shortcuts) {
        $shortcut = $shell.CreateShortcut($path)
        if ($shortcut.IconLocation -ne "$icon,0" -or $shortcut.TargetPath -ne "$target\Nuvio.exe") {
            throw "Upgrade changed $path to icon $($shortcut.IconLocation) and target $($shortcut.TargetPath)"
        }
    }
    $extra = "$target\app\unrelated.txt"
    [IO.File]::WriteAllText($extra, 'keep')
    Invoke-Installer /x $Msi "remove-$version"
    Assert-Preserved ($files + $extra)
    if (Test-Path "$target\Nuvio.exe") { throw 'Uninstall left the application installed' }
    Assert-UrlHandlers $null
    Write-Host "Upgrade and uninstall from $version preserved all unrelated files"
}
