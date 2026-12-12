# Reverse proxy and HTTPS (DOCKER-012)

nginx 1.30.8 in front of the five test servers, to reproduce what a real default proxy does to Cithara's requests, and to test sign-in over HTTPS with a self-signed certificate.

- **HTTP** ports 4611 to 4615: plain proxy with nginx's default request limits. A request line over 8 KB (a long `GET` such as a big playlist write, F-07) answers **414** here, not on the server.
- **HTTPS** ports 4621 to 4625: same proxy, certificate signed by a test CA that is generated on first start.

The limits are deliberately not tuned (`client_header_buffer_size 1k`, `large_client_header_buffers 4 8k`, `client_max_body_size 1m`). Do not change them: the point is the default.

## Run it

From `tools/api-compat/` (`.env` copied from `.env.example`, as for every target):

```sh
./up.sh proxy        # creates the certificates on the first start, then starts nginx
./down.sh proxy      # stops and removes the proxy; certificates and .data are kept
./logs.sh proxy      # nginx output
```

The proxy starts and stays up while no server is running. A server that is not running answers **502**; start it later and the proxy finds it within about 5 seconds, with no restart. Why: every `proxy_pass` target is a variable and nginx resolves it per request through Docker's DNS (`resolver 127.0.0.11 valid=5s`). With a fixed name nginx would refuse to start with `host not found in upstream` while the server services (DOCKER-004 to DOCKER-010) do not exist or are stopped.

## Port map

| Server | Upstream on the `subsonic-test` network | HTTP (host) | HTTPS (host) |
|---|---|---|---|
| Navidrome | `navidrome:4533` | 4611 | 4621 |
| Gonic | `gonic:80` | 4612 | 4622 |
| LMS | `lms:5082` | 4613 | 4623 |
| Ampache | `ampache:80` | 4614 | 4624 |
| Nextcloud Music | `nextcloud:80` | 4615 | 4625 |

Host ports are the variables `PROXY_HTTP_PORT_<SERVER>` and `PROXY_TLS_PORT_<SERVER>` of `.env`, published on `BIND_ADDRESS`. Inside the container the ports are fixed (4611 to 4615 and 4621 to 4625).

**Contract for the server tasks.** The design fixes the container ports, not the service names. The proxy expects the compose service of each server to be named `navidrome`, `gonic`, `lms`, `ampache` and `nextcloud`, listening on the port in the table (Nextcloud's database service is a different one, for example `db`). If a server task needs another name or port, set `PROXY_UPSTREAM_<SERVER>` (for example `PROXY_UPSTREAM_LMS=lms:5082`) in `.env`, or change the default in `proxy/compose.yaml`.

What the proxy forwards: `Host` as the client sent it (with the port), `X-Forwarded-Host`, `X-Forwarded-Proto` (`http` or `https`), `X-Forwarded-For`, `X-Real-IP`; HTTP/1.1 to the server. Responses are not buffered (streaming and Range requests pass through as they are), and read and send timeouts are one hour.

Nextcloud behind the proxy needs `TRUSTED_PROXIES` and `OVERWRITEPROTOCOL=https` for the HTTPS port, and the proxy's `Host` (`10.0.2.2:4625` and so on) among its trusted domains (DOCKER-009).

## Certificates

`make-cert.sh` runs by itself on the first `up.sh proxy`, as the one-shot service `proxy-cert` that uses the openssl of the nginx image (3.5), so the host needs no openssl. It writes to `tools/api-compat/.secrets/proxy/` (git-ignored):

| File | Content |
|---|---|
| `ca.crt` | the test CA ("Cithara API test CA", 10 years): the file to install on devices |
| `ca.key` | its private key, mode 600 |
| `server.crt`, `server.key` | the HTTPS certificate (CN `localhost`, 825 days) and its key |
| `server.san` | the names the certificate was made for |

The certificate covers `localhost`, `127.0.0.1`, `10.0.2.2` (the emulator's name for the host) and `ADVERTISED_HOST` from `.env`.

- It is idempotent: when the files exist, it changes nothing. You can also run it by hand on the host (`./proxy/make-cert.sh`; the macOS LibreSSL is enough, it was run with 3.3.6), and `CERT_DIR` and `ADVERTISED_HOST` can be set in the environment.
- When `ADVERTISED_HOST` changes (a phone on the LAN), run `./down.sh proxy` and `./up.sh proxy`: only the server certificate is reissued, the CA stays and devices that already trust it keep working.
- To start over (new CA, devices must install it again), delete `.secrets/proxy/` and start the proxy.
- On Linux the files created by the container belong to root; `ca.crt` and `server.crt` are world-readable, which is all a device needs.

Check it from the host:

```sh
openssl s_client -connect 127.0.0.1:4621 -servername localhost -CAfile .secrets/proxy/ca.crt </dev/null
curl --cacert .secrets/proxy/ca.crt https://127.0.0.1:4621/rest/ping.view
```

## Install the test CA on Android

Cithara trusts user-installed CAs (`app/src/main/res/xml/network_security_config.xml` has `<certificates src="user" />`), so installing `ca.crt` as a user CA is enough; nothing is installed in the app. The device needs a screen lock (PIN, pattern or password), or Android refuses to install a certificate.

Emulator (`cithara_mig37`, API 37, or `cithara_api24a`, API 24), with `ANDROID_SERIAL` set to the emulator so that no other device is touched:

```sh
adb push .secrets/proxy/ca.crt /sdcard/Download/cithara-test-ca.crt
```

Then on the device: Settings > Security & privacy > More security & privacy > Encryption & credentials > Install a certificate > CA certificate > Install anyway, and pick `cithara-test-ca.crt` in Downloads. On API 24: Settings > Security > Install from SD card (or Install from storage), pick the file, name it. Check under Encryption & credentials > Trusted credentials > User. Menu names differ a little between Android versions and makers.

The server address for HTTPS tests on the emulator is `https://10.0.2.2:4621` (Navidrome) to `https://10.0.2.2:4625` (Nextcloud Music); for the HTTP proxy, `http://10.0.2.2:4611` to `:4615`.

Phone on the same LAN:

1. In `.env` set `ADVERTISED_HOST` to the computer's LAN address and `BIND_ADDRESS=0.0.0.0`, allow ports 4611 to 4625 in the computer's firewall, and restart the proxy (`down.sh`, `up.sh`).
2. Copy `ca.crt` to the phone (AirDrop, USB file transfer or `adb push`) and install it as above. A managed phone (Intune) may forbid user CAs: ask the user first, and remove the CA afterwards (Settings > Encryption & credentials > User credentials, or Trusted credentials > User).
3. Use `https://<ADVERTISED_HOST>:4621` and so on. `localhost` on a device is the device itself, never the computer.

Never accept a consent or install prompt on the user's behalf; the project rule for the phone applies (ask before using it, restore it afterwards).

## Logs

nginx writes to the container output. The access log has the method, the path **without the query string**, the protocol, the status and the size, because Subsonic queries carry credentials (`p`, `t`, `s`, `apiKey`). The error log is set to `crit` for the same reason: upstream error lines quote the whole request line. The status in the access log tells a 502 (server down) from a 504 (timeout) and a 414 (request line too long).
