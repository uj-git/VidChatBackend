#!/usr/bin/env bash
# Runs the full e2e suite against BASE_URL (default http://localhost:8080).
# Exits non-zero unless every test in every suite is PASS, so "green" means green.
set -u
cd "$(dirname "$0")"
[ -d node_modules ] || npm install --silent
rm -f results/*.json
node rest.test.mjs; r1=$?
node ws.test.mjs;   r2=$?
echo "exit codes: rest=$r1 ws=$r2"
node summary.mjs; r3=$?
[ $r1 -eq 0 ] && [ $r2 -eq 0 ] && [ $r3 -eq 0 ]
