import type { Word } from './Api';

export interface StudyReview {
  word: string;
  recordId?: number;
  level: number;
  reviewTime: number;
}

export interface StudySession {
  queue: Word[];
  reviews: StudyReview[];
}

export function isStudyComplete(session: StudySession): boolean {
  return session.reviews.length > 0 && session.reviews.length === session.queue.length;
}

export function buildStudyQueue(details: Word[], dueRecords: Word[]): Word[] {
  const records = new Map<string, Word>();
  dueRecords.forEach((record: Word) => {
    if (!records.has(record.word)) { records.set(record.word, record); }
  });
  const queue: Word[] = [];
  details.forEach((detail: Word) => {
    const record = records.get(detail.word);
    if (!record) { return; }
    detail.id = record.id;
    detail.level = record.level;
    detail.translation = record.translation ?? detail.translation;
    queue.push(detail);
    records.delete(detail.word);
  });
  return queue;
}

export function recordStudyReview(session: StudySession, delta: number, now: number): StudySession {
  const current = session.queue[session.reviews.length];
  if (!current) { throw new Error('当前批次已经背完'); }
  const review: StudyReview = {
    word: current.word,
    recordId: current.id,
    level: delta === -99 ? 0 : Math.max(0, Math.min(12, (current.level ?? 0) + delta)),
    reviewTime: now
  };
  return { queue: session.queue, reviews: session.reviews.concat([review]) };
}

export function mergeStudyReviews(records: Word[], reviews: StudyReview[]): boolean {
  const pending = new Map<string, StudyReview>();
  reviews.forEach((review: StudyReview) => { pending.set(review.word, review); });
  let changed = false;
  records.forEach((record: Word) => {
    const review = pending.get(record.word);
    if (!review || (review.recordId !== undefined && record.id !== undefined && record.id !== review.recordId)) {
      return;
    }
    pending.delete(record.word);
    // A retry can find the same review already saved, or a newer review from another device.
    if ((record.reviewTime ?? 0) >= review.reviewTime) { return; }
    record.level = review.level;
    record.reviewTime = review.reviewTime;
    changed = true;
  });
  return changed;
}

export async function uploadStudySession(session: StudySession, loadRecords: () => Promise<Word[]>,
  saveRecords: (records: Word[]) => Promise<void>): Promise<boolean> {
  if (!isStudyComplete(session)) { return false; }
  const records = await loadRecords();
  if (mergeStudyReviews(records, session.reviews)) { await saveRecords(records); }
  return true;
}
