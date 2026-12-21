# TLS and Truststores

Every connection between services, and from a service to its database or broker, is encrypted with TLS. This
document explains how Acme Platform sets up the server certificate of a service, which certificate authorities a
service trusts, and how certificates are renewed without downtime.

## Server certificate

A service terminates TLS itself on port 8443. Its certificate and private key are mounted into the container by the
platform as PEM files:

```yaml
acme:
  platform:
    tls:
      server:
        enabled: true
        certificate: /etc/tls/server/tls.crt
        private-key: /etc/tls/server/tls.key
```

The certificate is issued by the internal certificate authority for the service's host name, for example
`permit-service.apps.example.ch`. Subject alternative names cover the short cluster name as well, so that calls from
inside the cluster validate too.

## Truststore

The truststore decides which certificate authorities a service accepts when it opens an outgoing connection. The
platform ships a truststore with the internal root and intermediate certificates and installs it as the JVM default
at startup, so `RestClient`, the JDBC driver and the Kafka client all use the same set.

Additional certificates, for instance of a partner's API, are added as PEM files in a directory:

```yaml
acme:
  platform:
    tls:
      truststore:
        include-defaults: true
        extra-certificates-dir: /etc/tls/extra
```

With `include-defaults: true` the JDK's public certificate authorities remain trusted in addition. Set it to `false`
for a service that should only talk to internal endpoints.

### Diagnosing handshake failures

`PKIX path building failed` means the server's chain does not lead to any certificate in the truststore. Check with

```bash
openssl s_client -connect partner.example.org:443 -showcerts
```

which issuer the server sends, and add that intermediate or root certificate - never the server's own leaf
certificate, which changes with every renewal.

`No subject alternative names matching` means the certificate is valid but issued for another host name; the client
address has to match one of the names in the certificate.

## Certificate renewal

Server certificates are valid for 90 days. The platform renews them automatically 30 days before expiry and replaces
the mounted files. The service watches the files and reloads its SSL context when they change, so open connections
continue and new ones use the new certificate. No restart is needed.

The reload interval is set with `acme.platform.tls.server.reload-interval` (default one minute). A failed reload -
for instance a key that does not match the certificate - is logged as an error and the previous certificate stays in
use.

### Expiry monitoring

The gauge `acme.tls.certificate.expiry` reports the remaining days of every certificate in use, server certificate
and truststore entries alike. Alert when it falls below 14 days: automatic renewal has failed then, and there is still
time to act before clients start to refuse connections.

## Mutual TLS

For endpoints that require client certificates, set `acme.platform.tls.server.client-auth: need`. The client
certificate's subject is then available as the principal, but it does not carry roles; authorization still relies on
the access token.
