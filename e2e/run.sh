#!/usr/bin/env bash
# Runs the full e2e suite against BASE_URL (default http://localhost:8080).
# Exits non-zero unless every test in every suite is PASS, so "green" means green.
set -u
cd "$(dirname "$0")"
[ -d node_modules ] || npm install --silent
rm -f results/*.json
node rest.test.mjs; r1=$?
node ws.test.mjs;   r2=$?
# Postman collection as an independent smoke run. Its Register body hardcodes +911234567890/testuser1,
# so on re-runs Register returns 400 and Login still succeeds; peerPhoneNumber must point at a real user.
npx newman run ../VidChatBackend.postman_collection.json -e ../VidChat_Local.postman_environment.json \
  --env-var "peerPhoneNumber=${PEER_PHONE:-+911234567891}" --reporters cli,json \
  --reporter-json-export results/newman.json; r3=$?
echo "exit codes: rest=$r1 ws=$r2 newman=$r3"
node summary.mjs; r4=$?
[ $r1 -eq 0 ] && [ $r2 -eq 0 ] && [ $r3 -eq 0 ] && [ $r4 -eq 0 ]
