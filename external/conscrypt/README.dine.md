Conscrypt 2.10.0, from <https://github.com/google/conscrypt> at `1f4f0db6f26c176a83e0671865e800f063abd282`: the Java
and native sources of `common`, `platform`, `constants` and `publicapi`, without tests. It links BoringSSL at
`3dc4b63808921e914a3fb1fa61869abc3938781b` (tag `0.20261105.0`), the commit that release's CI builds with.

- Sources keep the package `org.conscrypt`; `jarjar-rules.txt` renames it to `com.android.org.conscrypt`, as AOSP does.
- Left out, and not listed by the provider: the HPKE SPI of `android.crypto.hpke`, HKDF as a `KDF`, ML-KEM as a `KEM`,
  SPAKE2+, certificate transparency's log list. A host for which the network security policy demands transparency is
  rejected.
- The platform's trust (`TrustManagerFactory` with a null KeyStore, and the default trust manager) is `SecTrustManager`
  over SecTrust on iOS and `TrustManagerImpl` over `HostRootStore`, the host's CA bundle, on Linux. AOSP's
  `TrustedCertificateStore` is left out: its folders are writable by apps here. iOS has no `AndroidCAStore`.
- No app gets TLS 1.0 or 1.1, whatever its target SDK: `setEnabledProtocols` drops the names, and a list of nothing
  else fails the handshake.
- For several apps in one VM: a session resumes only for the trust manager that accepted it, so there is no persistent
  client cache; `TrustManagerImpl` parses foreign certificate objects anew, uses fixed providers and lets nobody set a
  hostname verifier. Setters for what we refuse throw `UnsupportedOperationException`. The default context with its
  sessions, `SSLParametersImpl`'s defaults, the buffer allocator, the named groups and `InternalProvider` are each run's own.
- After a handshake that didn't finish, a socket is closed (also after an `Error`) and an engine shows no session.
- The post-quantum key share and signatures are off by default (`Platform.isPqcDefault*`).
- Differs from upstream: `git diff --no-index <a checkout of the commit above> external/conscrypt`.
