"""Compare a disposable Compose deployment with its JAR running on the host."""

import argparse
import http.client
import json
import os
import secrets
import shlex
import signal
import socket
import subprocess
import tempfile
import time
from pathlib import Path


STANDARD = "gost-7-0-5-2008"
PROFILE = "gost-7-0-108-2022"
PROFILE_FIELDS = {
    "AUTHORS", "TITLE", "CONTAINER_TITLE", "YEAR", "VOLUME", "ISSUE", "PAGES",
    "PAGE_MEANING", "PUBLISHER", "CITY", "EDITION", "ISBN", "URL", "ACCESS_DATE",
    "DOI", "EDN", "DOCUMENT_TYPE",
}
DOI = "10.1038/nphys1170"
ISBN = "9780140328721"
HOST = "127.0.0.1"
SITE = "internet-resource"
CONTEXT = {"url": "https://example.test", "accessDate": "2024-03-15"}
REQUESTS = [
    ("health", None),
    ("schema", None),
    ("formatting-profiles", None),
    ("format", {"source_type": SITE, "fields": {"title": "Пример", **CONTEXT}}),
    ("format-profile", {"profile": PROFILE, "fields": {"DOCUMENT_TYPE": "Сайт", "TITLE": "Пример"},
                        "context": CONTEXT}),
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def text(value):
    return isinstance(value, str) and bool(value.strip())


def validate(operation, payload, body):
    require(isinstance(body, dict) and "detail" not in body, "Expected a successful JSON object")
    if operation == "health":
        require(body == {"status": "ok"}, "Service is not ready")
    elif operation == "schema":
        require(body["id"] == STANDARD and text(body["label"]) and body["version"] == "1.0.0",
                "Unexpected schema")
        for name in (SITE, "book", "journal-article"):
            template = body["types"][name]
            for key in ("fields", "parts"):
                require(isinstance(template[key], list) and template[key], f"Empty {name}.{key}")
    elif operation == "formatting-profiles":
        require(body["formatterVersion"] == "shared-short-v1", "Unexpected formatter version")
        profiles = body["profiles"]
        require(len(profiles) == 2 and {p["id"] for p in profiles} == {STANDARD, PROFILE}
                and all(text(p["label"]) for p in profiles), "Unexpected profiles")
        fields = body["fields"]
        require(isinstance(fields, list) and len(fields) == len(PROFILE_FIELDS)
                and all(map(text, fields)) and set(fields) == PROFILE_FIELDS, "Unexpected profile fields")
    elif operation in ("format", "format-profile"):
        require(body["title"] == "Пример" and body["source_type"] == SITE, "Unexpected source")
        if operation == "format":
            require(body["standard"] == STANDARD and body["version"] == "1.0.0", "Unexpected standard")
            prefix = "Пример [Электронный ресурс]"
        else:
            require(body["status"] == "FORMATTED" and body["issues"] == {}
                    and body["profile"] == PROFILE and body["formatterVersion"] == "shared-short-v1"
                    and text(body["profileLabel"]) and isinstance(body["warnings"], list)
                    and body["context"]["profile"] == "GOST108"
                    and all(body["context"][k] == v for k, v in CONTEXT.items()),
                    "Unexpected profile result")
            prefix = "Пример : сайт"
        expected = prefix + ". — URL: https://example.test (дата обращения: 15.03.2024)."
        require(body["formatted"] == expected, "Unexpected formatted reference")
    elif operation == "import":
        validate_import(payload["identifier"], body)
    else:
        raise ValueError(f"Unknown operation: {operation}")


def validate_import(identifier, body):
    doi = identifier == DOI
    provider, source_type, url, key = (
        ("Crossref", "journal-article", "https://doi.org/", "doi") if doi else
        ("Open Library", "book", "https://openlibrary.org/isbn/", "isbn")
    )
    require(body["identifier"] == identifier and body["provider"] == provider
            and body["source_url"] == url + identifier and body["source_type"] == source_type
            and body["template_type"] == source_type and body["standard"] == STANDARD
            and body["version"] == "1.0.0", "Unexpected import origin or schema")
    fields = body["fields"]
    required = ("authors", "year", "journal", "volume", "issue", "pages") if doi else (
        "authors", "year", "publisher"
    )
    require(fields[key] == identifier and text(body["title"]) and body["title"] == fields["title"]
            and all(isinstance(value, str) for value in fields.values())
            and all(text(fields.get(name)) for name in required),
            "Missing imported metadata")
    warnings = body["warnings"]
    require(isinstance(warnings, list) and warnings and all(map(text, warnings)), "Missing warnings")
    if not doi and not text(fields.get("city")):
        # Open Library may omit the city for this edition. Only that field may need correction.
        require(body["formatted"] is None and body["errors"] == {"city": "Заполните обязательное поле"}
                and len(warnings) >= 2, "Unexpected incomplete ISBN result")
    else:
        require(body["errors"] == {} and text(body["formatted"]) and body["title"] in body["formatted"],
                "Expected a complete reference")


def command(*args, env=None, check=True):
    print("+", shlex.join(args), flush=True)
    result = subprocess.run(args, env=env, check=check, text=True, stdout=subprocess.PIPE, timeout=60)
    output = result.stdout.strip()
    if output:
        print(output, flush=True)
    return output if result.returncode == 0 else None


def read_response(port, operation, payload, passwords, timeout):
    path = f"/api/{operation}/"
    method = "GET" if payload is None else "POST"
    data = None if payload is None else json.dumps(payload, ensure_ascii=False).encode()
    headers = {"Accept": "application/json"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    print(f"+ {method} http://{HOST}:{port}{path} {payload or ''}", flush=True)
    connection = http.client.HTTPConnection(HOST, port, timeout=timeout)
    try:
        connection.request(method, path, body=data, headers=headers)
        response = connection.getresponse()
        body = response.read().decode("utf-8")
        content_type = response.getheader("Content-Type", "")
        safe_body = body
        for password in passwords:
            if password:
                safe_body = safe_body.replace(password, "[redacted]")
        print(f"HTTP {response.status} {content_type} {safe_body}", flush=True)
        require(content_type.split(";")[0].strip().lower() == "application/json",
                f"{operation}: expected application/json")
        return response.status, json.loads(body)
    finally:
        connection.close()


def request(port, operation, payload, passwords):
    status, body = read_response(port, operation, payload, passwords, timeout=35)
    require(status == 200, f"{operation}: expected HTTP 200")
    return body


def compare(frontend, jar, live_imports, passwords):
    cases = REQUESTS.copy()
    if live_imports:
        cases.extend(("import", {"identifier": value}) for value in (DOI, ISBN))
    for operation, payload in cases:
        results = []
        failures = []
        for stand, port in (("Compose/Nginx", frontend), ("java -jar", jar)):
            print(f"{stand}: {operation}", flush=True)
            try:
                body = request(port, operation, payload, passwords)
                validate(operation, payload, body)
                results.append(json.dumps(body, sort_keys=True, allow_nan=False))
            except (OSError, http.client.HTTPException, ValueError, KeyError, TypeError) as error:
                failures.append(f"{stand} {operation}: {error}")
        require(not failures, "; ".join(failures))
        require(results[0] == results[1], f"Different JSON responses for {operation} {payload or ''}")
        print(f"Matched {operation} {payload or ''}", flush=True)
    print(f"Matched {len(cases)} requests", flush=True)


def wait_for_postgres(db):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        if command("docker", "exec", db, "pg_isready", "-h", HOST, "-U", "bibliography",
                   "-d", "bibliography", check=False) is not None:
            return
        time.sleep(1)
    raise TimeoutError("PostgreSQL did not accept TCP connections")


def wait_for_java(process, port, passwords):
    deadline = time.monotonic() + 90
    while (remaining := deadline - time.monotonic()) > 0:
        require(process.poll() is None, f"java -jar exited with {process.returncode}")
        try:
            status, body = read_response(port, "health", None, passwords, timeout=min(35, remaining))
        except ConnectionRefusedError:
            pass
        else:
            if status == 200:
                validate("health", None, body)
                if time.monotonic() >= deadline:
                    break
                return
            require(status == 503 and body == {"status": "not_ready"},
                    f"java -jar: unexpected health response (HTTP {status})")
        time.sleep(min(0.5, max(0, deadline - time.monotonic())))
    raise TimeoutError("java -jar did not become ready within 90 seconds")


def check(live_imports):
    command("docker", "version")
    command("docker", "compose", "version")
    command("java", "-version")
    command("docker", "compose", "exec", "-T", "backend", "java", "-version")
    command("docker", "compose", "exec", "-T", "frontend", "nginx", "-v")
    command("docker", "compose", "exec", "-T", "db", "postgres", "--version")
    binding = command("docker", "compose", "port", "frontend", "80")
    host, port = binding.split(":")
    require(host == HOST, "Expected a loopback frontend")
    for service in ("db", "backend", "frontend"):
        container = command("docker", "compose", "ps", "-q", service)
        command("docker", "inspect", "--format", "{{.Config.Image}} {{.Image}}", container)
        if service == "backend":
            backend = container

    with tempfile.TemporaryDirectory() as directory:
        jar = Path(directory) / "app.jar"
        cidfile = Path(directory) / "postgres.cid"
        command("docker", "cp", f"{backend}:/app/app.jar", str(jar))
        password = secrets.token_urlsafe(32)
        try:
            command("docker", "run", "--detach", "--rm", "--cidfile", str(cidfile),
                    "--publish", f"{HOST}::5432", "--env", "POSTGRES_PASSWORD",
                    "--env", "POSTGRES_USER=bibliography", "--env", "POSTGRES_DB=bibliography",
                    "postgres:17-alpine", env={**os.environ, "POSTGRES_PASSWORD": password})
            db = cidfile.read_text().strip()
            command("docker", "inspect", "--format", "{{.Config.Image}} {{.Image}}", db)
            db_binding = command("docker", "port", db, "5432/tcp")
            require(db_binding.startswith(HOST + ":"), "Expected loopback PostgreSQL")
            wait_for_postgres(db)
            with socket.socket() as reserved:
                reserved.bind((HOST, 0))
                java_port = reserved.getsockname()[1]
            env = {"PATH": os.environ["PATH"], "POSTGRES_PASSWORD": password, "LANG": "C.UTF-8",
                   "DATABASE_URL": f"jdbc:postgresql://{db_binding}/bibliography",
                   "SERVER_ADDRESS": HOST, "SERVER_PORT": str(java_port)}
            args = ["java", "-jar", str(jar)]
            print("+", shlex.join(args), f"on {HOST}:{java_port}", flush=True)
            process = subprocess.Popen(args, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
            try:
                passwords = (password, os.getenv("POSTGRES_PASSWORD"))
                wait_for_java(process, java_port, passwords)
                compare(int(port), java_port, live_imports, passwords)
            finally:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
        finally:
            if cidfile.exists():
                command("docker", "rm", "-f", "-v", cidfile.read_text().strip())


def interrupted(signum, frame):
    raise SystemExit(128 + signum)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--live-imports", action="store_true", help="Also query Crossref and Open Library")
    signal.signal(signal.SIGTERM, interrupted)
    check(parser.parse_args().live_imports)
