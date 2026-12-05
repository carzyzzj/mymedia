import fs from 'fs';

const [oldPath, newPath, outPath] = process.argv.slice(2);
if (!newPath) {
  console.log('usage: node merge-profile.js <old> <new> <out>');
  process.exit(2);
}

function readJson(p, fallback) {
  try {
    return JSON.parse(fs.readFileSync(p, 'utf8'));
  } catch (e) {
    return fallback;
  }
}

const isEmpty = (v) => v === null || v === undefined || v === '' || (Array.isArray(v) && v.length === 0);

const carried = [];

function fill(target, source, trail) {
  if (!source || typeof source !== 'object') return;
  for (const k of Object.keys(source)) {
    const sp = trail ? trail + '.' + k : k;
    const sv = source[k];
    const tv = target[k];
    if (isEmpty(tv) && !isEmpty(sv)) {
      target[k] = sv;
      carried.push(sp);
      continue;
    }
    if (tv && sv && typeof tv === 'object' && typeof sv === 'object' && !Array.isArray(tv) && !Array.isArray(sv)) {
      fill(tv, sv, sp);
    }
  }
}

const oldP = readJson(oldPath, null);
const newP = readJson(newPath, null);
if (!newP) {
  console.log('new profile unreadable');
  process.exit(3);
}

if (oldP) fill(newP, oldP, '');

if (carried.length) {
  newP.carried = { count: carried.length, keys: carried.slice(0, 40) };
}

const out = outPath || newPath;
fs.writeFileSync(out, JSON.stringify(newP, null, 2) + '\n');
console.log('merged ' + out + ', carried ' + carried.length + ' fields');
