# Adds a step to the MSI that sets the installed jar's date to the one its AOT cache was made with.
# Windows Installer stores dates without a time zone, and the JVM rejects the cache if the date differs.
# TODO Remove this once Nucleus does it: https://github.com/NucleusFramework/Nucleus/pull/1143
param([Parameter(Mandatory)][string]$Msi)
$ErrorActionPreference = 'Stop'

function Invoke-Com($object, $name, $arguments) {
	$object.GetType().InvokeMember($name, 'InvokeMethod', $null, $object, $arguments)
}
function Invoke-Sql($sql, $values = @()) {
	$view = Invoke-Com $database 'OpenView' @($sql)
	$record = Invoke-Com $installer 'CreateRecord' @($values.Count)
	for ($i = 0; $i -lt $values.Count; $i++) {
		$kind = if ($values[$i] -is [int]) { 'IntegerData' } else { 'StringData' }
		$record.GetType().InvokeMember($kind, 'SetProperty', $null, $record, @(($i + 1), $values[$i])) | Out-Null
	}
	Invoke-Com $view 'Execute' @($record) | Out-Null
	$view
}

$installer = New-Object -ComObject WindowsInstaller.Installer
$database = Invoke-Com $installer 'OpenDatabase' @((Resolve-Path $Msi).Path, 1)

$view = Invoke-Sql 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ?' @('InstallFiles')
$row = Invoke-Com $view 'Fetch' $null
$installFiles = $row.GetType().InvokeMember('IntegerData', 'GetProperty', $null, $row, @(1))

# The MSI installs read-only files, whose date PowerShell cannot change. The date is the one Nucleus gives the jars
# before training. Square brackets and braces mean something else to MSI. The path is relative because the install folder
# may contain quotes or brackets.
$command = '"[System64Folder]WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -Command ' +
	'"Get-ChildItem -LiteralPath app -Filter *.jar | Set-ItemProperty -Name IsReadOnly -Value 0; ' +
	'Get-ChildItem -LiteralPath app -Filter *.jar | Set-ItemProperty -Name LastWriteTimeUtc -Value ''1980-01-01T00:00:02''"'
# Run a command from a folder (34), ignore its result (64), during the install (1024), as the installer (2048).
Invoke-Sql 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (?, ?, ?, ?)' `
	@('PinJarDates', 3170, 'APPLICATIONFOLDER', $command) | Out-Null
Invoke-Sql 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (?, ?, ?)' `
	@('PinJarDates', 'NOT REMOVE', ($installFiles + 1)) | Out-Null
Invoke-Com $database 'Commit' $null | Out-Null
