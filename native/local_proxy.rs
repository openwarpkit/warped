use super::*;
use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use serde::Deserialize;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Options {
    pub(crate) http_only: bool,
    allow_socks4: bool,
    credentials: Option<Credentials>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Credentials {
    username: String,
    password: String,
}

impl Options {
    pub(crate) fn valid(&self) -> bool {
        if self.allow_socks4 && (self.http_only || self.credentials.is_some()) {
            return false;
        }
        self.credentials.as_ref().is_none_or(|c| {
            !c.username.contains(':')
                && [&c.username, &c.password].iter().all(|s| {
                    !s.trim().is_empty() && s.len() <= 255 && !s.chars().any(char::is_control)
                })
        })
    }
}

fn matches(expected: &[u8], supplied: &[u8]) -> bool {
    expected.len() == supplied.len() && boring::memcmp::eq(expected, supplied)
}

async fn field(sock: &mut TcpStream) -> Result<Vec<u8>> {
    let mut bytes = vec![0; sock.read_u8().await? as usize];
    sock.read_exact(&mut bytes).await?;
    Ok(bytes)
}

async fn cstring(sock: &mut TcpStream) -> Result<Vec<u8>> {
    let mut bytes = Vec::new();
    for _ in 0..=255 {
        let byte = sock.read_u8().await?;
        if byte == 0 {
            return Ok(bytes);
        }
        bytes.push(byte);
    }
    Err(SocksError::BadAddressType.into())
}

pub(super) enum Request {
    Socks5(u8, Target, u16),
    Socks4(Target, u16),
}

pub(super) async fn request(sock: &mut TcpStream, config: &Options) -> Result<Request> {
    match sock.read_u8().await? {
        4 => {
            if !config.allow_socks4 || config.credentials.is_some() || sock.read_u8().await? != 1 {
                sock.write_all(&[0, 91, 0, 0, 0, 0, 0, 0]).await?;
                return Err(SocksError::UnsupportedCommand.into());
            }
            let port = sock.read_u16().await?;
            let mut ip = [0; 4];
            sock.read_exact(&mut ip).await?;
            cstring(sock).await?;
            let target = if ip[..3] == [0, 0, 0] && ip[3] != 0 {
                let host = String::from_utf8(cstring(sock).await?)
                    .map_err(|_| SocksError::BadAddressType)?;
                if host.is_empty() {
                    return Err(SocksError::BadAddressType.into());
                }
                Target::Domain(host)
            } else {
                Target::Ip(Ipv4Addr::from(ip).into())
            };
            Ok(Request::Socks4(target, port))
        }
        VER => {
            let methods = field(sock).await?;
            let method = if config.credentials.is_some() { 2 } else { 0 };
            if !methods.contains(&method) {
                sock.write_all(&[VER, 0xff]).await?;
                return Err(SocksError::BadGreeting.into());
            }
            sock.write_all(&[VER, method]).await?;
            if let Some(login) = &config.credentials {
                let version = sock.read_u8().await?;
                let username = field(sock).await?;
                let password = field(sock).await?;
                let valid = (version == 1)
                    & matches(login.username.as_bytes(), &username)
                    & matches(login.password.as_bytes(), &password);
                sock.write_all(&[1, u8::from(!valid)]).await?;
                if !valid {
                    return Err(SocksError::BadGreeting.into());
                }
            }
            let (cmd, target, port) = read_command(sock).await?;
            Ok(Request::Socks5(cmd, target, port))
        }
        _ => Err(SocksError::BadVersion.into()),
    }
}

pub(super) async fn connect_v4(
    mut sock: TcpStream,
    stack: StackHandle,
    target: Target,
    port: u16,
) -> Result<()> {
    let failure = [0, 91, 0, 0, 0, 0, 0, 0];
    if port == 0 || !matches!(routes().decide(host_of(&target), port), Action::Proxy) {
        sock.write_all(&failure).await?;
        return Ok(());
    }
    let (sender, from_stack, leftover) = match open_tunneled(&stack, target, port).await {
        Ok(channel) => channel,
        Err(error) => {
            let _ = sock.write_all(&failure).await;
            return Err(error);
        }
    };
    sock.write_all(&[0, 90, 0, 0, 0, 0, 0, 0]).await?;
    sock.write_all(&leftover).await?;
    relay_tunneled(sock, sender, from_stack, half_close_linger()).await;
    Ok(())
}

pub(super) fn authorize_http(head: &[u8], config: &Options) -> Option<Vec<u8>> {
    let mut clean = Vec::with_capacity(head.len());
    let mut authorization = None;
    for (i, field) in head.split_inclusive(|b| *b == b'\n').enumerate() {
        if i != 0 && field != b"\r\n" {
            let name = field.iter().position(|b| *b == b':')?;
            if name == 0 || field[..name].iter().any(u8::is_ascii_whitespace) {
                return None;
            }
            if field[..name].eq_ignore_ascii_case(b"proxy-authorization") {
                if authorization.is_some() {
                    return None;
                }
                authorization = Some(field[name + 1..].trim_ascii());
                continue;
            }
        }
        clean.extend_from_slice(field);
    }
    if let Some(login) = &config.credentials {
        let auth = authorization?;
        let at = auth.iter().position(u8::is_ascii_whitespace)?;
        if !auth[..at].eq_ignore_ascii_case(b"basic") {
            return None;
        }
        let decoded = STANDARD.decode(auth[at..].trim_ascii()).ok()?;
        let pair = format!("{}:{}", login.username, login.password);
        if !matches(pair.as_bytes(), &decoded) {
            return None;
        }
    }
    Some(clean)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn options(login: bool) -> Options {
        Options {
            http_only: false,
            allow_socks4: false,
            credentials: login.then(|| Credentials {
                username: "alice".into(),
                password: "p:a".into(),
            }),
        }
    }

    async fn exchange(data: &[u8], config: &Options) -> (Result<Request>, Vec<u8>) {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mut client = TcpStream::connect(listener.local_addr().unwrap())
            .await
            .unwrap();
        let (mut sock, _) = listener.accept().await.unwrap();
        client.write_all(data).await.unwrap();
        client.shutdown().await.unwrap();
        let result = request(&mut sock, config).await;
        sock.shutdown().await.unwrap();
        let mut reply = vec![];
        client.read_to_end(&mut reply).await.unwrap();
        (result, reply)
    }

    #[tokio::test]
    async fn password_required_and_checked_before_connect() {
        let auth = options(true);
        let (result, reply) = exchange(&[5, 1, 0], &auth).await;
        assert!(result.is_err());
        assert_eq!(reply, [5, 255]);
        let (result, reply) = exchange(b"\x05\x01\x02\x01\x05alice\x03bad", &auth).await;
        assert!(result.is_err());
        assert_eq!(reply, [5, 2, 1, 1]);
        let (result, reply) = exchange(
            b"\x05\x02\x00\x02\x01\x05alice\x03p:a\x05\x01\x00\x03\x03a.b\x01\xbb",
            &auth,
        )
        .await;
        assert_eq!(reply, [5, 2, 1, 0]);
        assert!(
            matches!(result, Ok(Request::Socks5(1, Target::Domain(host), 443)) if host == "a.b")
        );
    }

    #[tokio::test]
    async fn anonymous_socks5_accepts_udp_and_v4_is_opt_in() {
        let mut config = options(false);
        let (result, reply) = exchange(&[5, 1, 0, 5, 3, 0, 1, 0, 0, 0, 0, 0, 0], &config).await;
        assert!(matches!(result, Ok(Request::Socks5(3, _, 0))));
        assert_eq!(reply, [5, 0]);
        let packet = b"\x04\x01\x00\x50\x00\x00\x00\x01uid\x00example.org\x00";
        assert!(exchange(packet, &config).await.0.is_err());
        config.allow_socks4 = true;
        assert!(
            matches!(exchange(packet,&config).await.0,Ok(Request::Socks4(Target::Domain(host),80)) if host == "example.org")
        );
        assert!(matches!(
            exchange(&[4, 1, 0, 80, 192, 0, 2, 1, 0], &config).await.0,
            Ok(Request::Socks4(Target::Ip(_), 80))
        ));
        config.credentials = options(true).credentials;
        assert!(!config.valid());
        assert!(exchange(packet, &config).await.0.is_err());
    }

    #[test]
    fn proxy_credentials_are_never_forwarded_to_the_origin() {
        let expected = b"GET http://example.org/ HTTP/1.1\r\nHost: example.org\r\nAuthorization: Bearer test\r\n\r\n";
        let supplied = b"GET http://example.org/ HTTP/1.1\r\nHost: example.org\r\npRoXy-aUthOriZation: Basic YWxpY2U6cDph\r\nAuthorization: Bearer test\r\n\r\n";
        assert_eq!(authorize_http(supplied, &options(true)).unwrap(), expected);
        assert_eq!(authorize_http(supplied, &options(false)).unwrap(), expected);
        assert!(authorize_http(expected, &options(true)).is_none());
        let invalid =
            b"CONNECT example.org:443 HTTP/1.1\r\nProxy-Authorization: Basic Zm9vOmJhcg==\r\n\r\n";
        assert!(authorize_http(invalid, &options(true)).is_none());
    }
}
