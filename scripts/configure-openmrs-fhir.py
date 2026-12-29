#!/usr/bin/env python3
"""Provision and validate a least-privilege OpenMRS FHIR source account."""

from getpass import getpass
import json
from pathlib import Path
import os
import re
import subprocess
import sys
import tempfile
from urllib.parse import quote

ROOT = Path(__file__).resolve().parents[1]
ENV_FILE = ROOT / ".env"
DEFAULT_CONTAINER = "openmrs-bidirectional-sync-sync-agent-1"
DEFAULT_FHIR_BASE = "http://backend:8080/openmrs/ws/fhir2/R4"
DEFAULT_REST_BASE = "http://backend:8080/openmrs/ws/rest/v1"
RESOURCES = ("Patient", "Encounter", "Observation")
REQUIRED_PRIVILEGES = ("Get Patients", "Get Encounters", "Get Observations")
ROLE_NAME = "FHIR Source Read Only"


def parse_env(path):
    values = {}
    if not path.exists():
        return values
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
            value = value[1:-1]
        values[key.strip()] = value
    return values


def dotenv_value(value):
    if "\n" in value or "\r" in value:
        raise ValueError("Newlines are not allowed in .env values")
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


def update_env(path, updates):
    lines = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
    pending = dict(updates)
    output = []
    for line in lines:
        match = re.match(r"^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=", line)
        if match and match.group(1) in pending:
            key = match.group(1)
            output.append(f"{key}={dotenv_value(pending.pop(key))}")
        else:
            output.append(line)
    if output and output[-1].strip():
        output.append("")
    for key, value in pending.items():
        output.append(f"{key}={dotenv_value(value)}")
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text("\n".join(output).rstrip() + "\n", encoding="utf-8")
    os.chmod(tmp, 0o600)
    os.replace(tmp, path)
    os.chmod(path, 0o600)


def curl_config_quote(value):
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "").replace("\r", "") + '"'


def docker_request(container, config_path, url, method="GET", payload=None, accept="application/json"):
    command = [
        "docker", "run", "--rm", "--user", "0:0", "--network", f"container:{container}",
        "-v", f"{config_path}:/run/openmrs-curl.conf:ro",
        "curlimages/curl:8.12.1", "--config", "/run/openmrs-curl.conf",
        "--silent", "--show-error", "--connect-timeout", "10", "--max-time", "45",
        "--request", method, "-H", f"Accept: {accept}",
        "--write-out", "\n__HTTP_STATUS__:%{http_code}",
    ]
    if payload is not None:
        payload_path = config_path.with_name("payload.json")
        payload_path.write_text(json.dumps(payload), encoding="utf-8")
        os.chmod(payload_path, 0o600)
        command[command.index("-v") + 1] = f"{config_path.parent}:/run/openmrs:ro"
        command[command.index("/run/openmrs-curl.conf")] = "/run/openmrs/curl.conf"
        command += ["-H", "Content-Type: application/json", "--data-binary", "@/run/openmrs/payload.json"]
    command.append(url)
    result = subprocess.run(command, capture_output=True, text=True, timeout=60)
    if result.returncode:
        raise RuntimeError(result.stderr.strip() or "Docker/curl request failed")
    match = re.search(r"\n__HTTP_STATUS__:(\d{3})$", result.stdout)
    if not match:
        raise RuntimeError("Could not read HTTP status from OpenMRS response")
    body = result.stdout[:match.start()]
    try:
        parsed = json.loads(body) if body else {}
    except json.JSONDecodeError:
        parsed = {"raw": body[:1000]}
    return int(match.group(1)), parsed


def fhir_check(container, config_path, base_url, label):
    failures = []
    print(f"\nChecking {label} access from the sync-agent network...")
    for resource in RESOURCES:
        url = f"{base_url.rstrip('/')}/{resource}?_count=1&_summary=count"
        command = [
            "docker", "run", "--rm", "--user", "0:0", "--network", f"container:{container}",
            "-v", f"{config_path}:/run/fhir-curl.conf:ro",
            "curlimages/curl:8.12.1", "--config", "/run/fhir-curl.conf",
            "--silent", "--show-error", "--output", "/dev/null",
            "--write-out", "%{http_code}", "--connect-timeout", "10", "--max-time", "30",
            "-H", "Accept: application/fhir+json", url,
        ]
        try:
            result = subprocess.run(command, capture_output=True, text=True, timeout=45)
            status = result.stdout.strip()[-3:] if result.returncode == 0 else "ERROR"
            print(f"  {resource}: HTTP {status}")
            if result.returncode != 0 or status != "200":
                failures.append(resource)
                if result.stderr.strip():
                    print("   ", result.stderr.strip()[:300])
        except (OSError, subprocess.TimeoutExpired) as exc:
            print(f"  {resource}: ERROR ({exc})")
            failures.append(resource)
    return not failures


def provision_account(container, rest_base):
    print("\nAccount creation requires an OpenMRS administrator account.")
    print("The administrator password is requested privately and is never saved.")
    admin_user = input("OpenMRS administrator username: ").strip()
    if not admin_user:
        raise ValueError("Administrator username is required")
    admin_password = getpass("OpenMRS administrator password (hidden): ")
    if not admin_password:
        raise ValueError("Administrator password is required")

    username = input("New service-account username [sync_fhir_reader]: ").strip() or "sync_fhir_reader"
    if not re.fullmatch(r"[A-Za-z0-9_.-]{3,50}", username):
        raise ValueError("Invalid service-account username")
    if username.lower() in {"admin", "administrator", "root", "superuser"}:
        raise ValueError("Refusing an administrator username for the service account")
    password = getpass("New service-account password (hidden): ")
    if len(password) < 12 or not re.search(r"[a-z]", password) or not re.search(r"[A-Z]", password) or not re.search(r"\d", password):
        raise ValueError("Use at least 12 characters including upper-case, lower-case and a digit")
    given = input("Service-account person's given name [FHIR]: ").strip() or "FHIR"
    family = input("Service-account person's family name [Integration]: ").strip() or "Integration"

    with tempfile.TemporaryDirectory(prefix="openmrs-admin-") as temp_dir:
        os.chmod(temp_dir, 0o700)
        config = Path(temp_dir) / "curl.conf"
        config.write_text("user = " + curl_config_quote(admin_user + ":" + admin_password) + "\n", encoding="utf-8")
        os.chmod(config, 0o600)

        # Check the built-in Authenticated role. OpenMRS grants its privileges to
        # every logged-in user, in addition to explicitly assigned roles.
        status, auth_role = docker_request(
            container, config, rest_base + "/role?q=Authenticated&v=full&limit=10"
        )
        if status != 200:
            raise RuntimeError(f"Cannot inspect the built-in Authenticated role (HTTP {status}); refusing provisioning")
        auth_matches = [r for r in auth_role.get("results", []) if r.get("name", "").lower() == "authenticated"]
        if len(auth_matches) != 1:
            raise RuntimeError("Could not uniquely inspect the built-in Authenticated role; refusing provisioning")
        auth_privileges = [p.get("name", "") for p in auth_matches[0].get("privileges", [])]
        dangerous = [p for p in auth_privileges if re.match(r"^(Add|Edit|Delete|Purge|Void|Retire|Manage)\b", p, re.I)]
        if dangerous:
            raise RuntimeError("Authenticated role includes potentially powerful privileges: " + ", ".join(dangerous) + ". Review manually; no account created.")

        # Resolve exact core privilege names. Never guess from fuzzy matches.
        status, privilege_response = docker_request(
            container, config, rest_base + "/privilege?v=full&limit=1000"
        )
        if status != 200:
            raise RuntimeError(f"Cannot list OpenMRS privileges (HTTP {status}); no account created")
        by_name = {p.get("name", "").casefold(): p for p in privilege_response.get("results", [])}
        missing = [name for name in REQUIRED_PRIVILEGES if name.casefold() not in by_name]
        if missing:
            raise RuntimeError("Required privileges are absent: " + ", ".join(missing) + ". No account created.")

        # Refuse to reuse a same-named role unless it is an exact, safe match.
        status, role_response = docker_request(
            container, config, rest_base + "/role?q=" + quote(ROLE_NAME) + "&v=full&limit=20"
        )
        if status != 200:
            raise RuntimeError(f"Cannot inspect roles (HTTP {status})")
        role_matches = [r for r in role_response.get("results", []) if r.get("name") == ROLE_NAME and not r.get("retired")]
        wanted = set(REQUIRED_PRIVILEGES)
        if len(role_matches) > 1:
            raise RuntimeError("Multiple roles have the reserved FHIR Source Read Only name; resolve manually")
        if role_matches:
            role = role_matches[0]
            actual = {p.get("name") for p in role.get("privileges", [])}
            if actual != wanted or role.get("inheritedRoles"):
                raise RuntimeError("Existing FHIR Source Read Only role differs from the exact required privileges or has inherited roles; refusing to alter it")
            role_uuid = role.get("uuid")
        else:
            role_payload = {
                "name": ROLE_NAME,
                "description": "Dedicated read-only source account for FHIR Patient, Encounter and Observation extraction.",
                "privileges": [{"name": name} for name in REQUIRED_PRIVILEGES],
                "inheritedRoles": [],
            }
            status, created_role = docker_request(
                container, config, rest_base + "/role", "POST", role_payload
            )
            if status not in (200, 201) or not created_role.get("uuid"):
                raise RuntimeError(f"Role creation failed (HTTP {status}); response: {created_role}")
            role_uuid = created_role["uuid"]

        # Never reset or mutate an account that already exists.
        status, users = docker_request(
            container, config, rest_base + "/user?q=" + quote(username) + "&v=full&limit=50"
        )
        if status != 200:
            raise RuntimeError(f"Cannot check existing users (HTTP {status})")
        existing = [u for u in users.get("results", []) if u.get("username") == username]
        if existing:
            raise RuntimeError(f"User {username!r} already exists. No password or roles were changed; choose another username or use the existing-account option.")

        user_payload = {
            "username": username,
            "password": password,
            "systemId": "FHIR-SYNC-" + os.urandom(8).hex(),
            "person": {"names": [{"givenName": given, "familyName": family}], "gender": "O"},
            "roles": [{"uuid": role_uuid}],
        }
        status, created_user = docker_request(
            container, config, rest_base + "/user", "POST", user_payload
        )
        if status not in (200, 201) or not created_user.get("uuid"):
            raise RuntimeError(f"User creation failed (HTTP {status}); response: {created_user}")
        print(f"Created service account {username!r} with role {ROLE_NAME!r}.")
        print("The role has exactly the three selected core read privileges and no inherited roles.")
        print("The built-in Authenticated role was checked for broad write/manage privileges.")
        return username, password


def main():
    print("\nOpenMRS FHIR source-account setup")
    print("=================================")
    print("Run on the host where the sync-agent container runs. Repeat separately on Site A and Site B.")
    print("This provisions an OpenMRS user through the supported REST API; it does not write to the OpenMRS database.\n")

    current = parse_env(ENV_FILE)
    default_base = current.get("SYNC_OPENMRS_FHIR_BASE_URL") or DEFAULT_FHIR_BASE
    base = input(f"FHIR R4 base URL [{default_base}]: ").strip() or default_base
    base = base.rstrip("/")
    if not re.match(r"^https?://[^\s]+$", base):
        print("ERROR: enter a valid http(s) FHIR base URL.", file=sys.stderr)
        return 2
    rest_default = current.get("SYNC_OPENMRS_REST_BASE_URL") or DEFAULT_REST_BASE
    rest_base = input(f"OpenMRS REST v1 base URL [{rest_default}]: ").strip() or rest_default
    rest_base = rest_base.rstrip("/")
    if not re.match(r"^https?://[^\s]+$", rest_base):
        print("ERROR: enter a valid http(s) REST base URL.", file=sys.stderr)
        return 2
    container = input(f"Sync-agent container [{DEFAULT_CONTAINER}]: ").strip() or DEFAULT_CONTAINER
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", container):
        print("ERROR: invalid container name.", file=sys.stderr)
        return 2

    print("\nChoose account setup:")
    print("  1) Create a new dedicated read-only service account (recommended)")
    print("  2) Use an existing dedicated read-only service account")
    choice = input("Selection [1]: ").strip() or "1"
    if choice not in {"1", "2"}:
        print("ERROR: choose 1 or 2.", file=sys.stderr)
        return 2

    try:
        if choice == "1":
            username, password = provision_account(container, rest_base)
        else:
            username = input("Existing dedicated read-only OpenMRS username: ").strip()
            if not username or username.lower() in {"admin", "administrator", "root", "superuser"}:
                raise ValueError("Enter a dedicated non-administrator username")
            password = getpass("OpenMRS password (hidden): ")
            if not password:
                raise ValueError("Password is required")

        with tempfile.TemporaryDirectory(prefix="openmrs-fhir-") as temp_dir:
            os.chmod(temp_dir, 0o700)
            config = Path(temp_dir) / "curl.conf"
            config.write_text("user = " + curl_config_quote(username + ":" + password) + "\n", encoding="utf-8")
            os.chmod(config, 0o600)
            if not fhir_check(container, config, base, "service account"):
                print("\nFHIR validation failed. Credentials were NOT saved to .env.")
                if choice == "1":
                    print("The account may already have been created. Do not rerun account creation with the same username; inspect it in OpenMRS and use option 2 after correcting permissions.")
                return 1

        print("\nAll three FHIR resource checks passed.")
        if input("Save credentials to this host's .env? [y/N]: ").strip().lower() != "y":
            print("Cancelled; .env was not changed.")
            return 0
        update_env(ENV_FILE, {
            "SYNC_OPENMRS_FHIR_BASE_URL": base,
            "SYNC_OPENMRS_FHIR_USERNAME": username,
            "SYNC_OPENMRS_FHIR_PASSWORD": password,
            "SYNC_OPENMRS_FHIR_ENABLED": "false",
            "SYNC_OPENMRS_REST_APPLY_ENABLED": "false",
        })
        print(f"Saved credentials to {ENV_FILE}; permissions set to 600.")
        print("FHIR polling remains DISABLED. REST apply remains DISABLED.")

        print("\\nApply the saved .env settings:")
        print("  1) Apply now: force-recreate ONLY the sync-agent container")
        print("  2) Apply later: leave the running container unchanged; settings load the next time it is started/recreated")
        apply_choice = input("Selection [2]: ").strip() or "2"
        if apply_choice == "1":
            compose = ["docker", "compose", "-f", "docker-compose.yml"]
            if (ROOT / "docker-compose.openmrs.yml").exists():
                compose += ["-f", "docker-compose.openmrs.yml"]
            compose += ["up", "-d", "--no-deps", "--force-recreate", "sync-agent"]
            result = subprocess.run(compose, cwd=ROOT)
            if result.returncode:
                print("WARNING: .env was saved, but sync-agent recreation failed.")
                print("The saved settings will load the next time the sync-agent is started/recreated.")
                return result.returncode
            print("Only sync-agent was force-recreated; OpenMRS and MySQL were not restarted.")
        elif apply_choice == "2":
            print("Deferred. The running sync-agent keeps its current environment.")
            print("The saved settings will load the next time the sync-agent is started/recreated.")
        else:
            print("Invalid selection. .env was saved, but no container was restarted.")
            print("The saved settings will load the next time the sync-agent is started/recreated.")

        print("\nSetup complete. FHIR polling and clinical destination writes remain disabled.")
        print("Do not enable polling until synthetic-data-only extraction is enforced or the source contains only synthetic records.")
        return 0
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
