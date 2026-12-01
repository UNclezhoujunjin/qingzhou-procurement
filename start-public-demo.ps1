$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$repo=Join-Path $root '.cache/m2'
$dist=Join-Path $root 'frontend/dist'
& npm.cmd --prefix (Join-Path $root 'frontend') run build
if($LASTEXITCODE -ne 0){throw 'Frontend build failed.'}
& mvn.cmd -B -o -f (Join-Path $root 'backend/pom.xml') -s (Join-Path $root 'backend/settings.xml') -gs (Join-Path $root 'backend/settings.xml') "-Dmaven.repo.local=$repo" '-DskipTests' package
if($LASTEXITCODE -ne 0){throw 'Backend package failed.'}
$names=@('DB_URL','DB_USER','DB_PASSWORD','QINGZHOU_AI_API_KEY','DEMO_PORT','DEMO_COOKIE_SECURE','SPRING_PROFILES_ACTIVE','SPRING_DATASOURCE_URL','SPRING_DATASOURCE_USERNAME','SPRING_DATASOURCE_PASSWORD')
$saved=@{}
foreach($name in $names){$saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
try {
 foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$null,'Process')}
 $env:DEMO_PORT='5180'
 $env:DEMO_COOKIE_SECURE='false'
 $static=(New-Object System.Uri($dist+[IO.Path]::DirectorySeparatorChar)).AbsoluteUri
 $jar=Join-Path $root 'backend/target/procurement-0.1.0.jar'
 Write-Host 'Public demo: http://127.0.0.1:5180 (Ctrl+C stops and clears its memory database)'
 & java '-Xms64m' '-Xmx160m' '-XX:+UseSerialGC' '-jar' $jar '--spring.profiles.active=public-demo' "--spring.web.resources.static-locations=$static"
} finally {
 foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
}
