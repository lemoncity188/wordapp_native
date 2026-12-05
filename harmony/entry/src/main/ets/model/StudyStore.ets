import { util } from '@kit.ArkTS';
import { BusinessError } from '@kit.BasicServicesKit';
import { fileIo } from '@kit.CoreFileKit';
import { cryptoFramework } from '@kit.CryptoArchitectureKit';
import type { User } from './Api';
import type { StudySession } from './StudyProgress';

interface StudyIdentity {
  loginKey: string;
  user: User;
}

const FILE_NOT_FOUND = 13900002;

async function fingerprint(value: string): Promise<string> {
  const md = cryptoFramework.createMd('SHA256');
  await md.update({ data: new util.TextEncoder().encodeInto(value) });
  const digest = await md.digest();
  let hex = '';
  for (let i = 0; i < digest.data.length; i++) {
    hex += digest.data[i].toString(16).padStart(2, '0');
  }
  return hex;
}

export class StudyStore {
  private directory: string;

  constructor(directory: string) {
    this.directory = directory;
  }

  async loginKey(server: string, token: string): Promise<string> {
    return fingerprint(JSON.stringify([server.replace(/\/+$/, ''), token]));
  }

  async ownerKey(server: string, userId: number): Promise<string> {
    return fingerprint(JSON.stringify([server.replace(/\/+$/, ''), userId]));
  }

  async readUser(loginKey: string): Promise<User | undefined> {
    const raw = await this.read(this.directory + '/study-identity.json');
    if (!raw) { return undefined; }
    const identity = JSON.parse(raw) as StudyIdentity;
    return identity.loginKey === loginKey ? identity.user : undefined;
  }

  async saveUser(loginKey: string, user: User): Promise<void> {
    const identity: StudyIdentity = { loginKey: loginKey, user: user };
    await this.write(this.directory + '/study-identity.json', JSON.stringify(identity));
  }

  async readSession(owner: string): Promise<StudySession | undefined> {
    const raw = await this.read(this.sessionPath(owner));
    if (!raw) { return undefined; }
    const session = JSON.parse(raw) as StudySession;
    if (!Array.isArray(session.queue) || !Array.isArray(session.reviews) ||
      session.queue.length === 0 || session.reviews.length > session.queue.length) {
      throw new Error('无法读取本地学习进度');
    }
    return session;
  }

  async saveSession(owner: string, session: StudySession): Promise<void> {
    await this.write(this.sessionPath(owner), JSON.stringify(session));
  }

  async removeSession(owner: string): Promise<void> {
    await this.remove(this.sessionPath(owner));
  }

  async removeIdentity(): Promise<void> {
    await this.remove(this.directory + '/study-identity.json');
  }

  private sessionPath(owner: string): string {
    return this.directory + '/study-' + owner + '.json';
  }

  private async read(path: string): Promise<string | undefined> {
    try {
      return await fileIo.readText(path);
    } catch (error) {
      if ((error as BusinessError).code !== FILE_NOT_FOUND) { throw new Error('无法读取本地学习进度'); }
      return undefined;
    }
  }

  private async write(path: string, value: string): Promise<void> {
    // Replace the last checkpoint only after the new file has been flushed.
    const temporary = path + '.tmp';
    const file = await fileIo.open(temporary,
      fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.CREATE | fileIo.OpenMode.TRUNC);
    try {
      const byteLength = new util.TextEncoder().encodeInto(value).byteLength;
      if (await fileIo.write(file.fd, value) !== byteLength) { throw new Error('本地学习进度写入不完整'); }
      await fileIo.fsync(file.fd);
    } finally {
      await fileIo.close(file);
    }
    await fileIo.rename(temporary, path);
  }

  private async remove(path: string): Promise<void> {
    try {
      await fileIo.unlink(path);
    } catch (error) {
      if ((error as BusinessError).code !== FILE_NOT_FOUND) { throw new Error('无法清理本地学习进度'); }
    }
  }
}
