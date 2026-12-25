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

/**
 * 旧快照只用来补"本次真没采到"的空字段。
 * 超过这个年龄就不补了：否则站点把某字段删了/改名了，会被旧值悄悄填回去，
 * 校验照样通过，App 拿到一条已经失效的路径还以为是好的。
 */
const MAX_CARRY_AGE_MS = 7 * 24 * 60 * 60 * 1000;

const carried = [];

function fill(target, source, trail) {
  if (!source || typeof source !== 'object') return;
  for (const k of Object.keys(source)) {
    // carried 是上次合并留下的元信息，不参与兜底
    if (!trail && k === 'carried') continue;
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

if (oldP) {
  const ts = Date.parse(oldP.generatedAt || '');
  const age = Number.isFinite(ts) ? Date.now() - ts : Infinity;
  if (age <= MAX_CARRY_AGE_MS) {
    fill(newP, oldP, '');
  } else {
    console.log('previous profile too old (' + (oldP.generatedAt || 'unknown') + '), skip carry');
  }
}

if (carried.length) {
  newP.carried = { count: carried.length, keys: carried.slice(0, 40) };
}

const out = outPath || newPath;
fs.writeFileSync(out, JSON.stringify(newP, null, 2) + '\n');
console.log('merged ' + out + ', carried ' + carried.length + ' fields');
