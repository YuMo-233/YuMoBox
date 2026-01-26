# 生成应用签名哈希值的PowerShell脚本

# 配置参数
$keystorePath = "REDACTED_DIR\app\signature\REDACTED_KEYSTORE_NAME"
$keyAlias = "yumobox"
$storePassword = "REDACTED"
$keyPassword = "REDACTED"

# 生成SHA-1哈希值
Write-Host "生成SHA-1哈希值..."
$sha1Output = & keytool -list -v -keystore $keystorePath -alias $keyAlias -storepass $storePassword -keypass $keyPassword | Where-Object { $_ -like "*SHA1:*" }
$sha1Hash = $sha1Output -replace "SHA1: " -replace ":", ""
Write-Host "SHA-1: $sha1Hash"

# 生成SHA-256哈希值
Write-Host "\n生成SHA-256哈希值..."
$sha256Output = & keytool -list -v -keystore $keystorePath -alias $keyAlias -storepass $storePassword -keypass $keyPassword | Where-Object { $_ -like "*SHA256:*" }
$sha256Hash = $sha256Output -replace "SHA256: " -replace ":", ""
Write-Host "SHA-256: $sha256Hash"

# 生成Base64格式的哈希值（用于Facebook等服务）
Write-Host "\n生成Base64格式哈希值..."
$certBytes = & keytool -exportcert -alias $keyAlias -keystore $keystorePath -storepass $storePassword -keypass $keyPassword -rfc | Where-Object { $_ -notlike "-----BEGIN CERTIFICATE-----" -and $_ -notlike "-----END CERTIFICATE-----" -and $_ -ne "" }
$certContent = [string]::Join("", $certBytes) | ConvertTo-SecureString -AsPlainText -Force
$certBytes = [System.Convert]::FromBase64String([System.Runtime.InteropServices.Marshal]::PtrToStringAuto([System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($certContent)))

# 计算SHA-1哈希
$sha1 = [System.Security.Cryptography.SHA1]::Create()
$sha1HashBytes = $sha1.ComputeHash($certBytes)
$base64Hash = [System.Convert]::ToBase64String($sha1HashBytes)
Write-Host "Base64格式哈希值: $base64Hash"

# 清理临时变量
Remove-Variable -Name keystorePath, keyAlias, storePassword, keyPassword, sha1Output, sha1Hash, sha256Output, sha256Hash, certBytes, certContent, sha1, sha1HashBytes, base64Hash -ErrorAction SilentlyContinue
