[CmdletBinding(DefaultParameterSetName = 'Configure')]
param(
    [Parameter(Mandatory, ParameterSetName = 'Configure')][uri]$Server,
    [Parameter(ParameterSetName = 'Configure')][switch]$Pinyin,
    [Parameter(ParameterSetName = 'Configure')][switch]$English,
    [Parameter(ParameterSetName = 'Configure')][switch]$Dream,
    [Parameter(Mandatory, ParameterSetName = 'Disable')][switch]$Disable,
    [switch]$ProcessOnly
)
$ErrorActionPreference = 'Stop'
$address = $null
$token = $null
if (-not $Disable) {
    if (-not ($Pinyin -or $English -or $Dream)) {
        throw 'Choose at least one of -Pinyin, -English or -Dream.'
    }
    if (-not $Server.IsAbsoluteUri -or $Server.UserInfo -or $Server.Query -or $Server.Fragment -or
        ($Server.Scheme -ne 'https' -and
         ($Server.Scheme -ne 'http' -or $Server.Host -notin @('localhost','127.0.0.1','[::1]')))) {
        throw 'Specify an HTTPS base URL or a loopback HTTP URL without credentials, query or fragment.'
    }
    $address = $Server.AbsoluteUri.TrimEnd('/')
    $secret = Read-Host 'API token (empty for unauthenticated loopback)' -AsSecureString
    $token = [System.Net.NetworkCredential]::new('', $secret).Password
    if (-not $token -and -not $Server.IsLoopback) { throw 'API token required for remote service.' }
}

$settings = [ordered]@{
    JIZHU_INPUT_SERVER = $address
    JIZHU_INPUT_TOKEN = $token
    JIZHU_INPUT_SYNC = [int]$Pinyin.IsPresent
    JIZHU_ENGLISH_SYNC = [int]$English.IsPresent
    JIZHU_DREAM = [int]$Dream.IsPresent
}
foreach ($entry in $settings.GetEnumerator()) {
    $value = if (-not $Disable) { $entry.Value }
    [Environment]::SetEnvironmentVariable($entry.Key, $value, 'Process')
    if (-not $ProcessOnly) {
        [Environment]::SetEnvironmentVariable($entry.Key, $value, 'User')
    }
}
Write-Output 'Jizhu settings applied. Restart the target applications to inherit the environment.'
