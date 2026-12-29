#!/usr/bin/env bash
# Optional Linux interoperability test, no Apple SDK required.
# Build apple/swift-crypto 3.8.0 separately with 'swift build --target Crypto -c debug'.
# Set SWIFT_CRYPTO_DIR to that checkout. Uses libcrypto.so.3 for the CommonCrypto PBKDF2 API.
set -euo pipefail
cd "$(dirname "$0")/.."
crypto="$SWIFT_CRYPTO_DIR"
built="$(realpath "$crypto/.build/debug")"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
fixtures=${1:-app/build/relay-fixtures}
mkdir -p "$fixtures"
if ! test -f "$fixtures/android.txt"; then cp watchos/Tests/Fixtures/android.txt "$fixtures"; fi
watch="watchos/WatchRelay Watch App"
swiftc -frontend -parse "$watch"/*.swift
sed -e 's/import CryptoKit/import Crypto/' -e 's/import CommonCrypto/import LinuxPBKDF/' "$watch/Protocol.swift" > "$tmp/Protocol.swift"
sed 's/import CryptoKit/import Crypto/' watchos/Tests/main.swift > "$tmp/main.swift"
echo 'module LinuxPBKDF {header "shim.h" export *}' > "$tmp/module.modulemap"
cat > "$tmp/shim.h" <<'HEADER'
extern int PKCS5_PBKDF2_HMAC(const char*,int,const unsigned char*,int,int,const void*,int,unsigned char*);
extern const void *EVP_sha256(void);
typedef unsigned int CCPBKDFAlgorithm;
typedef unsigned int CCPseudoRandomAlgorithm;
enum { kCCPBKDF2=2, kCCPRFHmacAlgSHA256=3, kCCSuccess=0 };
static inline int CCKeyDerivationPBKDF(CCPBKDFAlgorithm a,const char *pw,long n,const unsigned char *salt,long len,CCPseudoRandomAlgorithm prf,unsigned int iterations,unsigned char *out,long outLen) {
    return a==kCCPBKDF2 && prf==kCCPRFHmacAlgSHA256 &&
      PKCS5_PBKDF2_HMAC(pw,(int)n,salt,(int)len,(int)iterations,EVP_sha256(),(int)outLen,out)==1 ? 0 : -1;
}
HEADER
mapfile -t objects < <(find "$built" -name '*.o' ! -path '*/Modules/*')
swiftc -I "$tmp" -I "$built/Modules" -I "$crypto/Sources/CCryptoBoringSSL/include" -I "$crypto/Sources/CCryptoBoringSSLShims/include" \
    "$tmp/Protocol.swift" "$watch/LinkSession.swift" "$tmp/main.swift" "${objects[@]}" \
    -Xlinker -l:libcrypto.so.3 -Xlinker -l:libstdc++.so.6 -o "$tmp/test"
"$tmp/test" "$fixtures"
