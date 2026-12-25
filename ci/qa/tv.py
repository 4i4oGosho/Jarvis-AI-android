"""A television that exists only in the test: pairs and obeys exactly as the published message definitions say.
The definitions come from the androidtvremote2 package, which speaks with real televisions every day."""
import hashlib, secrets, sys, threading, time
from OpenSSL import SSL, crypto
from cryptography import x509
from cryptography.hazmat.primitives import serialization
from google.protobuf.internal.decoder import _DecodeVarint
from google.protobuf.internal.encoder import _VarintBytes
from androidtvremote2.certificate_generator import generate_selfsigned_cert
from androidtvremote2.polo_pb2 import Options, OuterMessage
from androidtvremote2.remotemessage_pb2 import RemoteKeyCode, RemoteMessage
import socket

HOST = "0.0.0.0"
cert_pem, key_pem = generate_selfsigned_cert("atvremote/test/test/Toshiba TV/00:11:22:33:44:55")
paired = set()
volume = [20]
power = [True]


def log(*a):
    print("TV", *a, flush=True)


def context():
    c = SSL.Context(SSL.TLS_SERVER_METHOD)
    c.use_certificate(crypto.load_certificate(crypto.FILETYPE_PEM, cert_pem))
    c.use_privatekey(crypto.load_privatekey(crypto.FILETYPE_PEM, key_pem))
    stranger = crypto.X509Name(crypto.X509().get_subject()); stranger.CN = "Some other authority"
    c.set_client_ca_list([stranger])                              # a television may name whom it trusts and mean nobody
    c.set_verify(SSL.VERIFY_PEER | SSL.VERIFY_FAIL_IF_NO_PEER_CERT, lambda *a: True)
    return c


class Wire:
    def __init__(self, conn):
        self.c, self.b = conn, b""

    def read(self, kind):
        while True:
            try:
                n, p = _DecodeVarint(self.b, 0)
                if len(self.b) >= p + n:
                    m = kind()
                    m.ParseFromString(self.b[p:p + n])
                    self.b = self.b[p + n:]
                    return m
            except IndexError:
                pass
            self.b += self.c.recv(4096)

    def send(self, m):
        self.c.sendall(_VarintBytes(m.ByteSize()) + m.SerializeToString())


def numbers(cert):
    n = cert.public_key().public_numbers()
    return b"".join(v.to_bytes((v.bit_length() + 7) // 8, "big") for v in (n.n, n.e))


def reply():
    m = OuterMessage()
    m.protocol_version = 2
    m.status = OuterMessage.STATUS_OK
    return m


def pair(w, peer):
    r = w.read(OuterMessage)
    assert r.pairing_request.service_name == "atvremote" and r.status == 200 and r.protocol_version == 2, r
    log("pairing request from", r.pairing_request.client_name)
    m = reply(); m.pairing_request_ack.server_name = "test"; w.send(m)
    o = w.read(OuterMessage)
    assert o.options.preferred_role == Options.ROLE_TYPE_INPUT and o.options.input_encodings[0].type == Options.Encoding.ENCODING_TYPE_HEXADECIMAL, o
    m = reply(); e = m.options.output_encodings.add(); e.type = 3; e.symbol_length = 6; m.options.preferred_role = Options.ROLE_TYPE_OUTPUT; w.send(m)
    c = w.read(OuterMessage)
    assert c.configuration.client_role == Options.ROLE_TYPE_INPUT and c.configuration.encoding.symbol_length == 6, c
    nonce = secrets.token_bytes(2)
    mine = x509.load_pem_x509_certificate(cert_pem)
    secret = hashlib.sha256(numbers(peer) + numbers(mine) + nonce).digest()
    code = (secret[:1] + nonce).hex().upper()
    m = reply(); m.configuration_ack.SetInParent(); w.send(m)
    log("CODE", code)
    open("tv_code.txt", "w").write(code)
    s = w.read(OuterMessage)
    if s.secret.secret != secret:
        m = reply(); m.status = OuterMessage.STATUS_BAD_SECRET; w.send(m)
        return log("WRONG SECRET")
    paired.add(peer.public_bytes(serialization.Encoding.DER))
    m = reply(); m.secret_ack.secret = secret; w.send(m)
    log("PAIRED")


def remote(w, peer):
    if peer.public_bytes(serialization.Encoding.DER) not in paired:
        return log("STRANGER sent away")
    m = RemoteMessage(); m.remote_configure.code1 = 622; m.remote_configure.device_info.model = "Toshiba TV"; m.remote_configure.device_info.vendor = "Toshiba"; w.send(m)
    r = w.read(RemoteMessage)
    assert r.remote_configure.code1 and r.remote_configure.device_info.package_name == "atvremote", r
    log("features", r.remote_configure.code1)
    m = RemoteMessage(); m.remote_set_active.active = 622; w.send(m)
    assert w.read(RemoteMessage).HasField("remote_set_active")

    def tell_volume():
        v = RemoteMessage(); v.remote_set_volume_level.volume_max = 100; v.remote_set_volume_level.volume_level = volume[0]; w.send(v)
    tell_volume()
    m = RemoteMessage(); m.remote_start.started = power[0]; w.send(m)
    m = RemoteMessage(); m.remote_ping_request.val1 = 77; w.send(m)
    while True:
        r = w.read(RemoteMessage)
        if r.HasField("remote_ping_response"):
            assert r.remote_ping_response.val1 == 77
            log("PONG")
        elif r.HasField("remote_key_inject"):
            k = RemoteKeyCode.Name(r.remote_key_inject.key_code)
            assert r.remote_key_inject.direction == 3
            log("KEY", k)
            if "VOLUME_" in k and "MUTE" not in k:
                volume[0] += 1 if k.endswith("UP") else -1
                tell_volume()
            if k == "KEYCODE_POWER":
                power[0] = not power[0]
                m = RemoteMessage(); m.remote_start.started = power[0]; w.send(m)
        elif r.HasField("remote_app_link_launch_request"):
            log("LINK", r.remote_app_link_launch_request.app_link)
        else:
            log("?", r)


def serve(port, what):
    ctx = context()
    s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind((HOST, port)); s.listen(5)

    def one(raw):
        try:
            c = SSL.Connection(ctx, raw); c.set_accept_state(); c.do_handshake()
            what(Wire(c), c.get_peer_certificate().to_cryptography())
            c.shutdown()
        except (SSL.Error, OSError) as e:
            log("connection over", type(e).__name__)
        except AssertionError as e:
            log("PROBLEM", port, e)
        finally:
            raw.close()
    while True:
        raw, _ = s.accept()
        threading.Thread(target=one, args=(raw,), daemon=True).start()


threading.Thread(target=serve, args=(6467, pair), daemon=True).start()
threading.Thread(target=serve, args=(6466, remote), daemon=True).start()
log("ready")
while True:
    time.sleep(1)
