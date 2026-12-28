param(
    [Parameter(Mandatory)][string]$Msi,
    [Parameter(Mandatory)][string]$UpgradeDll
)

$ErrorActionPreference = 'Stop'
$installer = New-Object -ComObject WindowsInstaller.Installer
$database = $installer.OpenDatabase($Msi, 1)

function Invoke-Query($Sql, $Parameters = $null) {
    $view = $null
    try {
        $view = $database.OpenView($Sql)
        if ($null -eq $Parameters) { [void]$view.Execute() } else { [void]$view.Execute($Parameters) }
        if ($Sql.StartsWith('SELECT')) {
            while ($row = $view.Fetch()) {
                $row.GetType().InvokeMember('StringData', 'GetProperty', $null, $row, @(1))
            }
        }
    } catch {
        throw "MSI query failed for $Sql. $($_.Exception.Message)"
    } finally {
        if ($null -ne $view) { [void]$view.Close() }
    }
}

function Assert-Value($Sql, $Expected) {
    $values = @(Invoke-Query $Sql)
    if ($values.Count -ne 1 -or $values[0] -cne $Expected) {
        throw "Unexpected MSI layout for $Sql. Expected $Expected, got $values"
    }
}

Assert-Value 'SELECT `Value` FROM `Property` WHERE `Property` = ''UpgradeCode''' '{395990EE-9B8A-3548-922C-E7A23A495B8D}'
Assert-Value 'SELECT `Property` FROM `WixRemoveFolderEx`' 'RM_RF48431AECBD69377EA800D62616352F20'
Assert-Value 'SELECT `Action` FROM `CustomAction` WHERE `Source` = ''WixCA''' 'WixRemoveFoldersEx'
Assert-Value 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ''InstallInitialize''' '1500'
Assert-Value 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ''ProcessComponents''' '1600'
Assert-Value 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ''CreateShortcuts''' '4500'

$component = Invoke-Query 'SELECT `Component_` FROM `WixRemoveFolderEx`'
$lookup = Invoke-Query 'SELECT `Signature_` FROM `AppSearch` WHERE `Property` = ''RM_RF48431AECBD69377EA800D62616352F20'''
if (!$component -or !$lookup) { throw 'Missing jpackage cleanup identifiers' }

Invoke-Query 'DELETE FROM `InstallExecuteSequence` WHERE `Action` = ''WixRemoveFoldersEx'''
Invoke-Query 'DELETE FROM `CustomAction` WHERE `Action` = ''WixRemoveFoldersEx'''
Invoke-Query 'DELETE FROM `Binary` WHERE `Name` = ''WixCA'''
Invoke-Query 'DROP TABLE `WixRemoveFolderEx`'
Invoke-Query ('DELETE FROM `AppSearch` WHERE `Signature_` = ''{0}''' -f $lookup)
Invoke-Query ('DELETE FROM `RegLocator` WHERE `Signature_` = ''{0}''' -f $lookup)
Invoke-Query ('DELETE FROM `Registry` WHERE `Component_` = ''{0}''' -f $component)
Invoke-Query ('DELETE FROM `FeatureComponents` WHERE `Component_` = ''{0}''' -f $component)
Invoke-Query ('DELETE FROM `Component` WHERE `Component` = ''{0}''' -f $component)

$binary = $installer.CreateRecord(2)
$binary.GetType().InvokeMember('StringData', 'SetProperty', $null, $binary, @(1, 'UpgradeGuard'))
$binary.SetStream(2, $UpgradeDll)
Invoke-Query 'INSERT INTO `Binary` (`Name`, `Data`) VALUES (?, ?)' $binary
Invoke-Query 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (''DisableLegacyCleanup'', 3073, ''UpgradeGuard'', ''DisableLegacyCleanup'')'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''DisableLegacyCleanup'', ''NOT Installed'', 1510)'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''InstallExecute'', ''NOT Installed'', 1520)'
Invoke-Query 'UPDATE `InstallExecuteSequence` SET `Sequence` = 1530, `Condition` = ''NOT Installed'' WHERE `Action` = ''RemoveExistingProducts'''

Invoke-Query 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (''SaveShortcutIcon'', 65, ''UpgradeGuard'', ''SaveShortcutIcon'')'
Invoke-Query 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (''RestoreShortcutIcon'', 3137, ''UpgradeGuard'', ''RestoreShortcutIcon'')'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''SaveShortcutIcon'', ''NOT Installed'', 1505)'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''RestoreShortcutIcon'', ''NOT Installed AND RestoreShortcutIcon'', 4510)'

Invoke-Query 'INSERT INTO `CustomAction` (`Action`, `Type`, `Target`) VALUES (''RejectSharedFolder'', 19, ''Choose a dedicated folder named Nuvio, for example C:\Program Files\Nuvio.'')'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''RejectSharedFolder'', ''NOT Installed AND NOT (INSTALLDIR ~>> "\Nuvio\")'', 1390)'

# jpackage has no option for URL schemes. These rows belong to the component of Nuvio.exe, so uninstalling removes them.
Assert-Value 'SELECT `FileName` FROM `File` WHERE `FileName` = ''Nuvio.exe''' 'Nuvio.exe'
$exe = Invoke-Query 'SELECT `File` FROM `File` WHERE `FileName` = ''Nuvio.exe'''
$exeComponent = Invoke-Query 'SELECT `Component_` FROM `File` WHERE `FileName` = ''Nuvio.exe'''
foreach ($scheme in 'nuvio', 'stremio') {
    $key = "Software\Classes\$scheme"
    foreach ($row in @(
        @('Url', $key, '', "URL:$scheme"),
        @('UrlProtocol', $key, 'URL Protocol', ''),
        @('UrlIcon', "$key\DefaultIcon", '', "`"[#$exe]`",0"),
        @('UrlCommand', "$key\shell\open\command", '', "`"[#$exe]`" `"%1`"")
    )) {
        Invoke-Query ('INSERT INTO `Registry` (`Registry`, `Root`, `Key`, `Name`, `Value`, `Component_`) VALUES (''{0}'', 2, ''{1}'', ''{2}'', ''{3}'', ''{4}'')' -f
            ($scheme + $row[0]), $row[1], $row[2], $row[3], $exeComponent)
    }
}

Assert-Value 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ''RemoveExistingProducts''' '1530'
if ((Invoke-Query 'SELECT `Action` FROM `InstallExecuteSequence`' | Where-Object { $_ -match 'RemoveFoldersEx' }) -or
    (Invoke-Query 'SELECT `Name` FROM `Registry`' | Where-Object { $_ -like 'RM_RF*' }) -or
    (Invoke-Query 'SELECT `FileName` FROM `RemoveFile` WHERE `FileName` IS NOT NULL')) {
    throw 'Unsafe Windows installer cleanup'
}

$database.Commit()
