"""Run once against an isolated HTTPS test database. Deliberately exhausts rate limits."""
import argparse
import json
import secrets
import ssl
from urllib.error import HTTPError
from urllib.request import Request, urlopen

def main(base, cafile):
    context = ssl.create_default_context(cafile=cafile)
    def request(path, method="GET", body=None, headers=None):
        req = Request(base + path, method=method, data=None if body is None else json.dumps(body).encode(),
                      headers={"Content-Type":"application/json", **(headers or {})})
        try:
            response = urlopen(req, context=context, timeout=90)
        except HTTPError as exc:
            response=exc
        with response:
            return response.status, response.headers, response.read()

    assert base.startswith("https://")
    status, headers, _ = request("/health")
    assert status == 200 and "max-age" in headers["Strict-Transport-Security"]
    cors={"Origin":base,"Access-Control-Request-Method":"POST","Access-Control-Request-Headers":"Authorization"}
    status, headers, _=request("/auth/login","OPTIONS",headers=cors)
    assert status==200 and headers["Access-Control-Allow-Origin"]==base
    status, headers, _=request("/auth/login","OPTIONS",headers={**cors,"Origin":"https://unrelated.invalid"})
    assert status==400 and not headers.get("Access-Control-Allow-Origin")
    creds={"email":secrets.token_hex(8)+"@example.org","password":secrets.token_urlsafe(20)}
    for _ in range(12):
        assert request("/auth/login","POST",creds)[0]==401
    assert request("/auth/login","POST",creds)[0]==429
    for _ in range(11):
        status=request("/pairing/claim","POST",{"code":"000000","device_name":"limit test"})[0]
        if status==429:
            break
        assert status==400
    assert status==429
    print("PASS: trusted HTTPS, HSTS, exact-origin CORS, login and pairing throttling")

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--base",required=True)
    parser.add_argument("--ca",help="Trusted PEM for a private test CA")
    args=parser.parse_args()
    main(args.base.rstrip("/"),args.ca)
