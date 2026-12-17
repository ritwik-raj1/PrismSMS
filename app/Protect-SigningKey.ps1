# Run interactively on the owner's PC. Never paste passwords in a command.
[CmdletBinding()]
param(
    [string]$Keystore = (Join-Path $PSScriptRoot '../../../work/prism-development.p12')
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$path=(Resolve-Path -LiteralPath $Keystore).Path
$owner=[System.Security.Principal.WindowsIdentity]::GetCurrent().User
$acl=Get-Acl -LiteralPath $path
if ($acl.GetOwner([System.Security.Principal.SecurityIdentifier]) -ne $owner) {
    throw 'Run this helper as the Windows account that owns the signing key.'
}
if ((Read-Host 'Confirm you have an offline recovery copy and can open it. Type YES to change the password') -cne 'YES') {
    Write-Output 'No changes made.'
    return
}
# Change only the PKCS12 protection password. Keytool prompts on the terminal.
keytool.exe -storepasswd -storetype PKCS12 -keystore $path
if ($LASTEXITCODE -ne 0) { throw 'Keytool did not complete the password change.' }
$private=[System.Security.AccessControl.FileSecurity]::new()
$private.SetOwner($owner)
$private.SetAccessRuleProtection($true,$false)
foreach ($user in @($owner,[System.Security.Principal.SecurityIdentifier]::new('S-1-5-18'))) {
    $private.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new($user,'FullControl','Allow'))
}
Set-Acl -LiteralPath $path -AclObject $private
Write-Output 'Check the new password when prompted and compare the certificate fingerprint with your last APK.'
keytool.exe -list -storetype PKCS12 -keystore $path
Write-Output 'Store a new offline recovery copy and retire any older copies that used the previous password.'
