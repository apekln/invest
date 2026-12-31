#!/bin/sh
# 仅在本机运行，依赖 Java 17 和 Maven。临时证书随进程结束清理。
set -eu
cd "$(dirname "$0")/../.."
temp=$(mktemp -d)
trap 'rm -f "$temp/local.p12" "$temp/classpath"; rmdir "$temp"' EXIT
export SERVER_SSL_KEY_STORE="file:$temp/local.p12"
SERVER_SSL_KEY_STORE_PASSWORD=$(openssl rand -hex 20)
export SERVER_SSL_KEY_STORE_PASSWORD
keytool -genkeypair -alias local -keyalg RSA -storetype PKCS12 -keystore "$temp/local.p12" \
  -storepass:env SERVER_SSL_KEY_STORE_PASSWORD -dname CN=127.0.0.1 -ext SAN=IP:127.0.0.1 -validity 1
mvn -o -q test-compile dependency:build-classpath -Dmdep.outputFile="$temp/classpath"
echo '仅限合成数据 · 模拟短信 · https://127.0.0.1:18443/prototype/login.html'
java -cp "target/test-classes:target/classes:$(cat "$temp/classpath")" com.invest.web.LocalAuthServer
