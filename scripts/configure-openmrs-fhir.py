#!/usr/bin/env python3
"""Interactively validate and save read-only OpenMRS FHIR credentials."""

from getpass import getpass
import json
from pathlib import Path
import os
import re
import shlex
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
ENV_FILE = ROOT / ".env"
DEFAULT_CONTAINER = "openmrs-bidirectional-sync-sync-agent-1"
RESOURCES = ("Patient", "Encounter", "Observation")
KEYS = {
    "SYNC_OPENMRS_FHIR_BASE_URL": "http://backend:8080/openmrs/ws/fhir2/R4",
    "SYNC_OPENMRS_FHIR_USERNAME": "",
    "SYNC_OPENMRS_FHIR_PASSWORD": "",
    "SYNC_OPENMRS_FHIR_ENABLED": "false",
    "SYNC_OPENMRS_REST_APPLY_ENABLED": "false",
}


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
    content = "\n".join(output).rstrip() + "\n"
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(content, encoding="utf-8")
    os.chmod(tmp, 0o600)
    os.replace(tmp, path)
    os.chmod(path, 0o600)


def curl_config_quote(value):
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "").replace("\r", "") + '"'



def docker_api_request(container, config_path, url, method="GET", payload=None):
    command = [
        "docker", "run", "--rm", "--network", f"container:{container}",
        "-v", f"{config_path}:/run/openmrs-curl.conf:ro",
        "curlimages/curl:8.12.1", "--config", "/run/openmrs-curl.conf",
        "--silent", "--show-error", "--connect-timeout", "10", "--max-time", "45",
        "--request", method, "-H", "Accept: application/json",
        "-H", "Content-Type: application/json",
        "--write-out", "\n__HTTP_STATUS__:%{http_code}",
    ]
    if payload is not None:
        payload_path = config_path.with_name("payload.json")
        payload_path.write_text(json.dumps(payload), encoding="utf-8")
        os.chmod(payload_path, 0o600)
        # Mount the containing temporary directory so the payload remains private.
        command[command.index("-v") + 1] = f"{config_path.parent}:/run/openmrs:ro"
        command[command.index("/run/openmrs-curl.conf")] = "/run/openmrs/curl.conf"
        command += ["--data-binary", "@/run/openmrs/payload.json"]
    command.append(url)
    result = subprocess.run(command, capture_output=True, text=True, timeout=60)
    if result.returncode:
        raise RuntimeError(result.stderr.strip() or "Docker/curl request failed")
    match = re.search(r"\n__HTTP_STATUS__:(\d{3})$", result.stdout)
    if not match:
        raise RuntimeError("Could not read HTTP status from OpenMRS REST response")
    body = result.stdout[:match.start()]
    try:
        parsed = json.loads(body) if body else {}
    except json.JSONDecodeError:
        parsed = {"raw": body[:1000]}
    return int(match.group(1)), parsed


def provision_readonly_user(container, fhir_base):
    print("\nOptional: create the dedicated account automatically through OpenMRS REST.")
    print("This requires an OpenMRS administrator account with user/role management privileges.")
    if input("Create the account now? [y/N]: ").strip().lower() != "y":
        return None

    rest_base = input("OpenMRS REST v1 base URL [http://backend:8080/openmrs/ws/rest/v1]: ").strip()
    rest_base = (rest_base or "http://backend:8080/openmrs/ws/rest/v1").rstrip("/")
    if not re.match(r"^https?://[^\s]+$", rest_base):
        raise ValueError("Invalid OpenMRS REST URL")

    admin_user = input("OpenMRS administrator username: ").strip()
    admin_password = getpass("OpenMRS administrator password (hidden): ")
    if not admin_user or not admin_password:
        raise ValueError("Administrator credentials are required for account provisioning")

    username = input("New service-account username [sync_fhir_reader]: ").strip() or "sync_fhir_reader"
    if not re.fullmatch(r"[A-Za-z0-9_.-]{3,50}", username):
        raise ValueError("Invalid service-account username")
    if username.lower() in {"admin", "administrator", "root", "superuser"}:
        raise ValueError("Refusing an administrator username for the service account")
    password = getpass("New service-account password (hidden): ")
    if len(password) < 12:
        raise ValueError("Use a service-account password of at least 12 characters")
    given = input("Service-account person's given name [FHIR]: ").strip() or "FHIR"
    family = input("Service-account person's family name [Integration]: ").strip() or "Integration"

    with tempfile.TemporaryDirectory(prefix="openmrs-admin-") as temp_dir:
        os.chmod(temp_dir, 0o700)
        config = Path(temp_dir) / "curl.conf"
        config.write_text("user = " + curl_config_quote(admin_user + ":" + admin_password) + "\n", encoding="utf-8")
        os.chmod(config, 0o600)

        status, privilege_response = docker_api_request(
            container, config, rest_base + "/privilege?v=full&limit=1000"
        )
        if status != 200:
            raise RuntimeError(f"Cannot list OpenMRS privileges (HTTP {status}); no account was created")
        privileges = privilege_response.get("results", [])
        safe = []
        for item in privileges:
            name = item.get("name", "")
            lower = name.lower()
            resource_match = any(term in lower for term in ("patient", "encounter", "observation", "obs"))
            read_only_name = bool(re.match(r"^(get|view|view all|view patients|view encounters|view observations)\b", lower))
            dangerous = any(term in lower for term in ("add ", "edit ", "delete ", "purge ", "void ", "retire ", "manage ", "create "))
            if resource_match and read_only_name and not dangerous and item.get("uuid"):
                safe.append(item)
        print("\nExisting candidate read privileges found on this OpenMRS installation:")
        for item in safe:
            print("  - " + item["name"])
        if not safe:
            raise RuntimeError("No recognizable read privileges were found. No account was created; inspect this server's privilege catalogue first.")

        print("\nEnter the exact privilege names to grant, comma-separated.")
        print("Select only the read privileges required for Patient, Encounter and Observation.")
        selected_names = [part.strip() for part in input("Privileges: ").split(",") if part.strip()]
        by_name = {item["name"]: item for item in safe}
        if len(selected_names) != len(set(selected_names)) or any(name not in by_name for name in selected_names):
            raise RuntimeError("Selection includes a duplicate or privilege not in the safe candidate list")
        covered = " ".join(selected_names).lower()
        for resource, aliases in {
            "Patient": ("patient",),
            "Encounter": ("encounter",),
            "Observation": ("observation", "obs"),
        }.items():
            if not any(alias in name.lower() for name in selected_names for alias in aliases):
                raise RuntimeError(f"No read privilege selected for {resource}; no account was created")

        role_name = "FHIR Source Read Only"
        from urllib.parse import quote
        status, role_response = docker_api_request(
            container, config, rest_base + "/role?q=" + quote(role_name) + "&v=full"
        )
        if status != 200:
            raise RuntimeError(f"Cannot check existing roles (HTTP {status})")
        matches = [r for r in role_response.get("results", []) if r.get("name") == role_name and not r.get("retired")]
        if matches:
            role = matches[0]
            existing = {p.get("name") for p in role.get("privileges", [])}
            wanted = set(selected_names)
            inherited = role.get("inheritedRoles", [])
            if existing != wanted or inherited:
                raise RuntimeError("An existing FHIR Source Read Only role has different privileges/inherited roles. Refusing to modify it automatically.")
            role_uuid = role["uuid"]
        else:
            payload = {
                "name": role_name,
                "description": "Dedicated read-only source account for OpenMRS FHIR Patient, Encounter and Observation extraction.",
                "privileges": [{"uuid": by_name[name]["uuid"]} for name in selected_names],
                "inheritedRoles": [],
            }
            status, created = docker_api_request(container, config, rest_base + "/role", "POST", payload)
            if status not in (200, 201) or not created.get("uuid"):
                raise RuntimeError(f"Could not create least-privilege role (HTTP {status}); response: {created}")
            role_uuid = created["uuid"]

        status, user_response = docker_api_request(
            container, config, rest_base + "/user?q=" + quote(username) + "&v=default"
        )
        if status != 200:
            raise RuntimeError(f"Cannot check whether service account exists (HTTP {status})")
        if any(u.get("username") == username for u in user_response.get("results", [])):
            raise RuntimeError(f"User {username!r} already exists; refusing to change its password or roles")

        payload = {
            "username": username,
            "password": password,
            "systemId": "FHIR-SYNC-" + os.urandom(8).hex(),
            "person": {"names": [{"givenName": given, "familyName": family}], "gender": "U"},
            "roles": [{"uuid": role_uuid}],
        }
        status, created_user = docker_api_request(container, config, rest_base + "/user", "POST", payload)
        if status not in (200, 201) or not created_user.get("uuid"):
            raise RuntimeError(f"Could not create service account (HTTP {status}); response: {created_user}")
        print("Created the new service account and a role with no inherited roles.")
        print("Verify its effective privileges in the OpenMRS UI before using it.")
        return username, password


def main():
    print("\nOpenMRS FHIR read-only credential setup")
    print("---------------------------------------")
    print("Run this on the same host as the sync-agent container.")
    print("Use a dedicated, read-only OpenMRS account, NOT an administrator.\n")

    current = parse_env(ENV_FILE)
    base = input(f"FHIR base URL [{current.get('SYNC_OPENMRS_FHIR_BASE_URL') or KEYS['SYNC_OPENMRS_FHIR_BASE_URL']}]: ").strip()
    base = base or current.get("SYNC_OPENMRS_FHIR_BASE_URL") or KEYS["SYNC_OPENMRS_FHIR_BASE_URL"]
    base = base.rstrip("/")
    if not re.match(r"^https?://[^\s]+$", base):
        print("ERROR: enter a valid http(s) FHIR base URL.", file=sys.stderr)
        return 2

    container = input(f"Sync-agent container [{DEFAULT_CONTAINER}]: ").strip() or DEFAULT_CONTAINER
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", container):
        print("ERROR: invalid container name.", file=sys.stderr)
        return 2

    try:
        provisioned = provision_readonly_user(container, base)
    except Exception as exc:
        print(f"ERROR: account provisioning failed: {exc}", file=sys.stderr)
        return 2
    if provisioned:
        username, password = provisioned
    else:
        username = input("Existing dedicated read-only OpenMRS username: ").strip()
        if not username:
            print("ERROR: username is required.", file=sys.stderr)
            return 2
        if username.lower() in {"admin", "administrator", "root", "superuser"}:
            print("ERROR: use a dedicated non-administrator account, not this username.", file=sys.stderr)
            return 2
        password = getpass("OpenMRS password (input hidden): ")
        if not password:
            print("ERROR: password is required.", file=sys.stderr)
            return 2

    # Keep credentials out of command-line arguments and Docker environment variables.
    with tempfile.TemporaryDirectory(prefix="openmrs-fhir-") as temp_dir:
        os.chmod(temp_dir, 0o700)
        config = Path(temp_dir) / "curl.conf"
        config.write_text("user = " + curl_config_quote(username + ":" + password) + "\n", encoding="utf-8")
        os.chmod(config, 0o600)

        failures = []
        print("\nChecking credentials from the sync-agent network namespace...")
        for resource in RESOURCES:
            url = f"{base}/{resource}?_count=1&_summary=count"
            command = [
                "docker", "run", "--rm", "--network", f"container:{container}",
                "-v", f"{config}:/run/fhir-curl.conf:ro",
                "curlimages/curl:8.12.1",
                "--config", "/run/fhir-curl.conf",
                "--silent", "--show-error", "--output", "/dev/null",
                "--write-out", "%{http_code}",
                "--connect-timeout", "10", "--max-time", "30",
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


    if failures:
        print("\nCredentials were NOT written to .env because validation failed.")
        print("Check the account privileges, password, URL and Docker network, then rerun.")
        return 1

    print("\nAll three read-only FHIR checks passed.")
    print("The script will save credentials locally and keep both safety switches OFF.")
    if input("Save these settings to .env? [y/N]: ").strip().lower() != "y":
        print("Cancelled; .env was not changed.")
        return 0

    update_env(ENV_FILE, {
        "SYNC_OPENMRS_FHIR_BASE_URL": base,
        "SYNC_OPENMRS_FHIR_USERNAME": username,
        "SYNC_OPENMRS_FHIR_PASSWORD": password,
        "SYNC_OPENMRS_FHIR_ENABLED": "false",
        "SYNC_OPENMRS_REST_APPLY_ENABLED": "false",
    })
    print(f"Saved settings to {ENV_FILE}; file permissions set to 600.")
    print("FHIR polling remains DISABLED. REST apply remains DISABLED.")

    if input("\nRecreate ONLY the sync-agent now to load .env? [y/N]: ").strip().lower() == "y":
        compose = ["docker", "compose", "-f", "docker-compose.yml"]
        if (ROOT / "docker-compose.openmrs.yml").exists():
            compose += ["-f", "docker-compose.openmrs.yml"]
        compose += ["up", "-d", "--no-deps", "--force-recreate", "sync-agent"]
        result = subprocess.run(compose, cwd=ROOT)
        if result.returncode:
            print("WARNING: .env was saved, but sync-agent recreation failed.")
            return result.returncode
        print("Sync-agent recreated. No OpenMRS backend or database containers were restarted.")
    else:
        print("Not restarted. Apply the settings later by recreating only sync-agent.")

    print("\nSetup complete. This script does NOT enable FHIR polling or clinical writes.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
