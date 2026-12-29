#!/usr/bin/env bash
#
# Friendly entry point for the interactive OpenMRS FHIR service-account setup.
# Run this script from any working directory; paths are resolved relative to
# this file so the repository does not need to be the current directory.
#
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
PYTHON_HELPER="${SCRIPT_DIR}/configure-openmrs-fhir.py"

fail() {
    printf 'ERROR: %s\n' "$*" >&2
    exit 1
}

command -v python3 >/dev/null 2>&1 || fail "python3 is required. Install Python 3 and retry."
command -v docker >/dev/null 2>&1 || fail "Docker is required. Install Docker and retry."
[[ -f "${PYTHON_HELPER}" ]] || fail "Python setup helper not found: ${PYTHON_HELPER}"
[[ -f "${REPO_ROOT}/docker-compose.yml" ]] || fail "Run this from a valid sync repository checkout; docker-compose.yml was not found."

# Keep the Python helper as the single implementation of provisioning,
# validation and .env updates. This shell script is the supported operator
# entry point and forwards any optional arguments unchanged.
exec python3 "${PYTHON_HELPER}" "$@"
