// Prints a PASS/PARTIAL/FAIL table for every suite in results/ and exits 1 unless everything passed.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.join(path.dirname(fileURLToPath(import.meta.url)), 'results');
const rows = [];
let green = true;
for (const suite of ['rest', 'ws']) {
  const file = path.join(dir, `${suite}.json`);
  if (!fs.existsSync(file)) { rows.push([suite, '-', '-', '-', 'missing']); green = false; continue; }
  const results = JSON.parse(fs.readFileSync(file, 'utf8'));
  const n = (r) => results.filter((x) => x.result === r).length;
  rows.push([suite, n('PASS'), n('PARTIAL'), n('FAIL'), results.length]);
  if (n('PASS') !== results.length || results.length === 0) green = false;
  results.filter((x) => x.result !== 'PASS').forEach((x) => console.log(`  ${x.result}: [${suite}] ${x.feature}`));
}
console.log('\n| Suite | PASS | PARTIAL | FAIL | Total |\n|---|---|---|---|---|');
rows.forEach((r) => console.log(`| ${r.join(' | ')} |`));
process.exit(green ? 0 : 1);
