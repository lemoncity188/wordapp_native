const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { stripTypeScriptTypes } = require('node:module');

async function verify() {
  const model = path.join(__dirname, '../harmony/entry/src/main/ets/model/StudyProgress.ets');
  const source = stripTypeScriptTypes(fs.readFileSync(model, 'utf8'));
  const { buildStudyQueue, recordStudyReview, uploadStudySession } =
    await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

  const server = [
    { id: 4, word: 'apple', level: 11, reviewTime: 1, translation: '最新释义', extra: true },
    { id: 8, word: 'mist', level: 8, reviewTime: 40 },
    { id: 12, word: 'day', level: 5, reviewTime: 1 },
    { id: 16, word: 'other', level: 2, reviewTime: 3 },
    { id: 20, word: 'replaced', level: 2, reviewTime: 1 }
  ];
  const details = ['apple', 'mist', 'day', 'removed', 'replaced'].map(word => ({ word }));
  let session = {
    queue: buildStudyQueue(details, [
      { id: 4, word: 'apple', level: 12 },
      { id: 8, word: 'mist', level: 0 },
      { id: 12, word: 'day', level: 5 },
      { id: 17, word: 'removed', level: 2 },
      { id: 19, word: 'replaced', level: 2 }
    ]),
    reviews: []
  };
  let reads = 0;
  let writes = 0;
  const load = async () => { reads++; return structuredClone(server); };
  const save = async records => { writes++; server.splice(0, server.length, ...records); };

  session = recordStudyReview(session, 1, 10);
  assert.equal(await uploadStudySession(session, load, save), false);
  assert.equal(reads, 0);
  assert.equal(writes, 0);

  // Restore the checkpoint halfway through the batch.
  session = JSON.parse(JSON.stringify(session));
  session = recordStudyReview(session, -1, 20);
  session = recordStudyReview(session, -99, 30);
  session = recordStudyReview(session, 1, 35);
  session = recordStudyReview(session, 1, 36);
  assert.deepEqual(session.reviews.map(review => review.level), [12, 0, 0, 3, 3]);

  await assert.rejects(uploadStudySession(session, load, async records => {
    await save(records);
    throw new Error('response lost after save');
  }), /response lost/);
  assert.equal(writes, 1);
  assert.equal(await uploadStudySession(session, load, save), true);
  assert.equal(writes, 1, 'retry must not write an already saved review a second time');
  assert.deepEqual(server, [
    { id: 4, word: 'apple', level: 12, reviewTime: 10, translation: '最新释义', extra: true },
    { id: 8, word: 'mist', level: 8, reviewTime: 40 },
    { id: 12, word: 'day', level: 0, reviewTime: 30 },
    { id: 16, word: 'other', level: 2, reviewTime: 3 },
    { id: 20, word: 'replaced', level: 2, reviewTime: 1 }
  ]);
  console.log('PASS: local batch recovery, no early upload, safe retry, and latest server fields preserved.');
}

verify().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
