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

# The MSI installs read-only files, whose date cannot be changed. The date is the one Nucleus gives the jars before
# training. The path is relative and the calls are .NET's because PowerShell cannot work in a folder with brackets.
$command = 'foreach ($f in [IO.Directory]::GetFiles(''app'', ''*.jar'')) { ' +
	'[IO.File]::SetAttributes($f, ''Normal''); [IO.File]::SetLastWriteTimeUtc($f, ''1980-01-01T00:00:02'') }'
# MSI expands brackets and braces unless they are written as [\x].
$command = '"[System64Folder]WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -Command "' +
	($command -replace '[\[\]{}]', '[\$0]') + '"'
# Run a command from a folder (34), ignore its result (64), during the install (1024), as the installer (2048).
Invoke-Sql 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (?, ?, ?, ?)' `
	@('PinJarDates', 3170, 'APPLICATIONFOLDER', $command) | Out-Null
Invoke-Sql 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (?, ?, ?)' `
	@('PinJarDates', 'NOT REMOVE', ($installFiles + 1)) | Out-Null
Invoke-Com $database 'Commit' $null | Out-Null
