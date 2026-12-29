#!/usr/bin/env python3
"""Interactively validate and save read-only OpenMRS FHIR credentials."""

from getpass import getpass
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

    username = input("Dedicated read-only OpenMRS username: ").strip()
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

    container = input(f"Sync-agent container [{DEFAULT_CONTAINER}]: ").strip() or DEFAULT_CONTAINER
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", container):
        print("ERROR: invalid container name.", file=sys.stderr)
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

        # Clear Python references before leaving the temporary directory.
        del password
        del username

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
