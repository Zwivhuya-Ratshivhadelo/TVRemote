"""Reads what the TV last told the phone (from the relay), unlocks it with LINK_KEY and prints a summary.
Only for checking from GitHub that the TV is up to date; nothing is sent to the TV unless the commit says "send ..."."""
import hashlib, json, os, ssl, sys, time
import paho.mqtt.client as mqtt
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

secret = os.environ["LINK_KEY"].strip()
key = hashlib.sha256(("lrh-key:" + secret).encode()).digest()
base = "lrh/" + hashlib.sha256(("lrh-topic:" + secret).encode()).hexdigest()[:24]
got = {}

def on_message(c, u, m):
    got[m.topic.split("/")[-1]] = m.payload

c = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="lrh-probe-%d" % int(time.time()))
c.tls_set(cert_reqs=ssl.CERT_REQUIRED)
c.on_message = on_message
c.on_connect = lambda c, u, f, rc, p=None: c.subscribe(base + "/#")
c.connect("broker.hivemq.com", 8883, 30)
c.loop_start(); time.sleep(3)
# "send <command> [json args]" in the commit message: sends one command to the TV first (e.g. send update_check).
cmd = os.environ.get("CMD", "").strip().splitlines()[0] if os.environ.get("CMD") else ""
if cmd == "pushwake":
    # A test "wake" through Google push, exactly as the phone sends it.
    import base64, hmac as hm, urllib.request, urllib.parse
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import padding as pd
    k = json.loads(AESGCM(key).decrypt(*(lambda b: (b[:12], b[12:], None))(open("signing/push-key.json.bin", "rb").read())))
    got_push = {}
    def b64(x): return base64.urlsafe_b64encode(x).rstrip(b"=")
    now = int(time.time())
    head = b64(b'{"alg":"RS256","typ":"JWT"}'); claims = b64(json.dumps({"iss": k["client_email"], "scope": "https://www.googleapis.com/auth/firebase.messaging", "aud": k["token_uri"], "iat": now, "exp": now + 3600}).encode())
    pk = serialization.load_pem_private_key(k["private_key"].encode(), None)
    jwt = head + b"." + claims + b"." + b64(pk.sign(head + b"." + claims, pd.PKCS1v15(), hashes.SHA256()))
    tok = json.loads(urllib.request.urlopen(k["token_uri"], urllib.parse.urlencode({"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": jwt}).encode()).read())["access_token"]
    for _ in range(20):
        if "push" in got: break
        time.sleep(1)
    tv = json.loads(AESGCM(key).decrypt(got["push"][:12], got["push"][12:], None))["token"]
    t = str(int(time.time() * 1000))
    sig = hm.new(("lrh-push:" + secret).encode(), ("wake:" + t).encode(), hashlib.sha256).hexdigest()
    body = json.dumps({"message": {"token": tv, "data": {"c": "wake", "t": t, "s": sig}, "android": {"priority": "HIGH", "ttl": "60s"}}}).encode()
    rq = urllib.request.Request("https://fcm.googleapis.com/v1/projects/living-room-bae99/messages:send", body, {"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
    try: print("PUSH SENT", urllib.request.urlopen(rq).read().decode()[:200], file=sys.stderr)
    except Exception as e: print("PUSH FAILED", e, getattr(e, "read", lambda: b"")()[:300], file=sys.stderr)
    iv = os.urandom(12); import uuid
    time.sleep(8)
    c.publish(base + "/cmd", iv + AESGCM(key).encrypt(iv, json.dumps({"c": "diag", "t": int(time.time() * 1000), "n": str(uuid.uuid4())}).encode(), None))
    time.sleep(8)
if cmd.startswith("send "):
    import uuid
    parts = cmd[5:].split(" ", 1)
    o = {"c": parts[0], "t": int(time.time() * 1000), "n": str(uuid.uuid4())}
    if len(parts) > 1: o.update(json.loads(parts[1]))
    iv = os.urandom(12)
    c.publish(base + "/cmd", iv + AESGCM(key).encrypt(iv, json.dumps(o).encode(), None))
    time.sleep(12)
time.sleep(7); c.loop_stop()

out = {"topics": sorted(got)}
def opened(b):
    try: return AESGCM(key).decrypt(b[:12], b[12:], None)
    except Exception: return None
if "on" in got: out["online"] = got["on"].decode(errors="replace")
for t in ("state", "tvset", "found", "inst", "diag", "plugout", "plugsay", "push"):
    if t in got:
        p = opened(got[t]); out[t] = json.loads(p) if p else "could not unlock"
if "apps" in got:
    p = opened(got["apps"])
    if p:
        a = json.loads(p); out["apps"] = [(x.get("label"), x.get("on")) for x in a]
if "snap" in got:
    p = opened(got["snap"])
    if p:
        z = p.index(b"\0"); out["snap"] = p[:z].decode()
        open("snap.jpg", "wb").write(p[z + 1:])
print(json.dumps(out, indent=1)[:200000])
