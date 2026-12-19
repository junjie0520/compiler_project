#!/usr/bin/env bash
# Compatibility entry point for the former standalone experiment.
set -euo pipefail
cd "$(dirname "$0")/../.."
make build
cp target/project.jar target/project-cycle-experiment.jar
