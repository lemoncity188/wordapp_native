import { common } from '@kit.AbilityKit';
import { media } from '@kit.MediaKit';
import { Api, AuthBody, MobileBody, BookBody, SaveBody, SoundBody, FeedbackBody, RemoveBody,
  User, Word, LibraryGroup, Book, RecordData, due, officialDefinition, phrases, VipBody, encrypt } from '../model/Api';
import { privacyText } from '../model/Privacy';
import { applyAppearance, saveDarkAppearance } from '../model/Appearance';
import { buildStudyQueue, isStudyComplete, recordStudyReview, StudySession, uploadStudySession } from '../model/StudyProgress';
import { StudyStore } from '../model/StudyStore';

function displayError(message: string, fallback: string): string {
  return message && /[\u4e00-\u9fff]/.test(message) ? message : fallback;
}

@CustomDialog
struct AccountFormDialog {
  controller?: CustomDialogController;
  forVip: boolean = false;
  onSubmit: (value: string) => Promise<void> = async () => {};
  @State submitting: boolean = false;
  @State value: string = '';
  @State errorMessage: string = '';

  async submit(): Promise<void> {
    const value = this.value.trim();
    if (!value || this.submitting) { return; }
    this.submitting = true;
    this.errorMessage = '';
    try {
      await this.onSubmit(value);
      this.controller?.close();
    } catch (error) {
      this.errorMessage = displayError((error as Error).message, '提交失败，请重试');
    } finally {
      this.submitting = false;
    }
  }

  build() {
    Column({ space: 14 }) {
      Text(this.forVip ? '设置 VIP' : '用户意见')
        .fontSize(18).fontWeight(FontWeight.Medium).fontColor($r('app.color.text_primary'))
      if (this.forVip) {
        TextInput({ placeholder: '请输入用户名', text: this.value })
          .height(44).fontSize(14).enabled(!this.submitting)
          .onChange((value: string) => { this.value = value; })
      } else {
        TextArea({ placeholder: '请输入建议或反馈', text: this.value })
          .height(112).fontSize(14).enabled(!this.submitting)
          .onChange((value: string) => { this.value = value; })
      }
      if (this.errorMessage) {
        Text(this.errorMessage).width('100%').fontSize(13).fontColor($r('app.color.error_text'))
      }
      Row({ space: 10 }) {
        Button('取消').layoutWeight(1).height(40).fontSize(14)
          .fontColor($r('app.color.button_secondary_text')).backgroundColor($r('app.color.button_secondary_surface')).enabled(!this.submitting)
          .onClick(() => { this.controller?.close(); })
        Button(this.submitting ? '提交中…' : this.forVip ? '确认设置' : '提交反馈')
          .layoutWeight(1).height(40).fontSize(14).backgroundColor($r('app.color.button_primary'))
          .enabled(!this.submitting && this.value.trim().length > 0)
          .onClick(() => { this.submit(); })
      }.width('100%')
    }.width('100%').padding(20)
  }
}

@Entry
@Component
struct Index {
  private api: Api = new Api();
  private player?: media.AVPlayer;
  private noticeTimer: number = -1;
  private accountDialog?: CustomDialogController;
  private studyStore?: StudyStore;
  private studySession?: StudySession;
  private studyOwner: string = '';
  @StorageLink('darkAppearance') darkAppearance: boolean = false;
  @State appearanceChanging: boolean = false;
  @State ready: boolean = false;
  @State loggedIn: boolean = false;
  @State studyLoaded: boolean = false;
  @State studySyncPending: boolean = false;
  @State busy: boolean = false;
  @State notice: string = '';
  @State tab: number = 0;
  @State authMode: number = 0;
  @State mobile: string = '';
  @State password: string = '';
  @State repeatPassword: string = '';
  @State privacyRegistration: boolean = false;
  @State editing: boolean = false;
  @State dictionaries: boolean = false;
  @State expanded: number[] = [];
  @State countdown: number = 0;
  private countdownTimer: number = -1;
  @State username: string = '';
  @State code: string = '';
  @State agreed: boolean = false;
  @State server: string = 'http://47.97.107.100:8088/api/';
  @State groups: LibraryGroup[] = [];
  @State words: Word[] = [];
  @State selected: number[] = [];
  @State bookTitle: string = '';
  @State queue: Word[] = [];
  @State cursor: number = 0;
  @State revealed: boolean = false;
  @State translation: string = '';
  @State user: User = { userId: 0, username: '', vip: 0 };
  @State showingPrivacy: boolean = false;
  @State showingVIP: boolean = false;

  aboutToAppear(): void {
    this.execute(async () => {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
      this.studyStore = new StudyStore(context.filesDir);
      await this.api.init(context);
      this.server = this.api.baseURL; this.ready = true; this.loggedIn = this.api.token.length > 0;
      if (this.api.token) { await this.loadStudy(); }
    });
  }
  aboutToDisappear(): void {
    this.player?.release();
    clearInterval(this.countdownTimer);
    clearTimeout(this.noticeTimer);
  }

  showNotice(message: string): void {
    clearTimeout(this.noticeTimer);
    this.notice = message;
    this.noticeTimer = setTimeout(() => { this.notice = ''; }, 3000);
  }

  async changeAppearance(dark: boolean): Promise<void> {
    if (this.appearanceChanging || dark === this.darkAppearance) { return; }
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
    const previous = this.darkAppearance;
    this.appearanceChanging = true;
    this.darkAppearance = dark;
    try {
      await applyAppearance(context, dark);
      await saveDarkAppearance(context, dark);
    } catch {
      this.darkAppearance = previous;
      await applyAppearance(context, previous).catch(() => {});
      this.showNotice('样式切换失败，请重试');
    } finally {
      this.appearanceChanging = false;
    }
  }

  async execute(work: () => Promise<void>, fallback: string = '操作失败，请重试'): Promise<void> {
    if (this.busy) { return; }
    this.busy = true;
    try { await work(); } catch (error) {
      this.showNotice(displayError((error as Error).message, fallback));
    }
    finally { this.loggedIn = this.api.token.length > 0; this.busy = false; }
  }
  async authenticate(): Promise<void> {
    if (!/^\d{11}$/.test(this.mobile) || this.password.length < 6) { throw new Error('请输入11位手机号和至少6位密码'); }
    if (this.authMode !== 0 && this.password !== this.repeatPassword) { throw new Error('两次密码输入不一致'); }
    if (this.authMode === 1 && !this.username.trim()) { throw new Error('请输入用户名'); }
    if (this.authMode !== 0 && (!this.code || (this.authMode === 1 && !this.agreed))) { throw new Error('请同意隐私政策并输入验证码'); }
    await this.api.saveURL(this.server);
    const body = new AuthBody(); body.mobile = await encrypt(this.mobile); body.password = await encrypt(this.password);
    if (this.authMode !== 0) { body.verificationCode = this.code; }
    if (this.authMode === 1) { body.username = this.username; body.roles = 'editor'; body.avatar = 'https://lemoncity.oss-cn-shanghai.aliyuncs.com/avatar/avater01.png'; }
    if (this.authMode === 0) {
      const token = await this.api.post<string>('user/login', body);
      if (!token || typeof token !== 'string') { throw new Error('登录未返回有效凭证'); }
      await this.api.saveToken(token); this.password = ''; this.loggedIn = true;
      await this.loadStudy();
    } else {
      await this.api.post<Object>(this.authMode === 1 ? 'user/register' : 'user/change/password', body);
      this.authMode = 0; this.showNotice('操作成功，请登录');
    }
  }
  async loadStudy(refreshUnstarted: boolean = false): Promise<void> {
    const store = this.requireStudyStore();
    const loginKey = await store.loginKey(this.api.baseURL, this.api.token);
    const cachedUser = await store.readUser(loginKey);
    if (cachedUser && await this.resumeStudy(cachedUser, refreshUnstarted)) { return; }

    this.studyLoaded = false;
    const user = await this.api.post<User>('user/info');
    if (!user?.userId) { throw new Error('无法识别当前学习账号'); }
    this.user = user;
    await store.saveUser(loginKey, user);
    if (await this.resumeStudy(user, refreshUnstarted)) { return; }

    const records = await this.fetchStudyRecords();
    if (user.vip === 0 && records.length > 200) { throw new Error('普通会员最多学习200个单词'); }
    const pending = records.filter((item: Word) => due(item, Date.now()));
    const details = pending.length > 0 ? await this.api.post<Word[] | null>('userWordRecord/load/adv', pending) : [];
    const session: StudySession = { queue: buildStudyQueue(details ?? [], pending), reviews: [] };
    this.studyOwner = await store.ownerKey(this.api.baseURL, user.userId);
    if (session.queue.length > 0) {
      await store.saveSession(this.studyOwner, session);
    } else if (refreshUnstarted) {
      await store.removeSession(this.studyOwner);
    }
    this.showStudySession(session);
  }

  private requireStudyStore(): StudyStore {
    if (!this.studyStore) { throw new Error('本地学习进度存储尚未准备好'); }
    return this.studyStore;
  }

  private async resumeStudy(user: User, refreshUnstarted: boolean): Promise<boolean> {
    const store = this.requireStudyStore();
    const owner = await store.ownerKey(this.api.baseURL, user.userId);
    const session = await store.readSession(owner);
    if (!session || (refreshUnstarted && session.reviews.length === 0)) { return false; }
    this.user = user;
    this.studyOwner = owner;
    this.showStudySession(session);
    await this.syncStudy();
    return true;
  }

  private showStudySession(session: StudySession): void {
    this.studySession = session;
    this.queue = session.queue;
    this.cursor = session.reviews.length;
    this.studySyncPending = isStudyComplete(session);
    this.studyLoaded = true;
    this.revealed = false;
    this.editing = false;
    this.dictionaries = false;
  }

  private async fetchStudyRecords(requireComplete: boolean = false): Promise<Word[]> {
    const data = await this.api.post<RecordData>('userWordRecord/load');
    if (requireComplete && !data?.recordComplete) { throw new Error('服务器学习记录暂时不可用'); }
    const records = JSON.parse(data?.recordComplete || '[]') as Word[];
    if (!Array.isArray(records)) { throw new Error('无法读取服务器学习记录'); }
    return records;
  }

  private async saveStudyRecords(records: Word[]): Promise<void> {
    const body = new SaveBody(); body.recordComplete = JSON.stringify(records);
    await this.api.post<Object>('userWordRecord/update', body);
  }

  private async syncStudy(): Promise<void> {
    const session = this.studySession;
    if (!session) { return; }
    const uploaded = await uploadStudySession(session, () => this.fetchStudyRecords(true),
      (records: Word[]) => this.saveStudyRecords(records));
    if (!uploaded) { return; }
    await this.requireStudyStore().removeSession(this.studyOwner);
    this.studySession = undefined;
    this.studySyncPending = false;
    this.showNotice('学习记录已同步');
  }

  async grade(delta: number): Promise<void> {
    if (!this.studySession) { throw new Error('当前批次尚未加载'); }
    const next = recordStudyReview(this.studySession, delta, Date.now());
    await this.requireStudyStore().saveSession(this.studyOwner, next);
    this.showStudySession(next);
    await this.syncStudy();
  }

  async saveTranslation(): Promise<void> {
    const session = this.studySession;
    if (!session) { throw new Error('当前批次尚未加载'); }
    const records = await this.fetchStudyRecords();
    const index = records.findIndex((item: Word) => item.word === session.queue[this.cursor].word);
    if (index < 0) { throw new Error('记录不存在，请刷新'); }
    records[index].translation = this.translation;
    await this.saveStudyRecords(records);
    const queue = JSON.parse(JSON.stringify(session.queue)) as Word[];
    queue[this.cursor].translation = this.translation;
    const next: StudySession = { queue: queue, reviews: session.reviews };
    await this.requireStudyStore().saveSession(this.studyOwner, next);
    this.studySession = next;
    this.queue = queue;
    this.showNotice('释义已保存');
  }
  async speak(): Promise<void> {
    try {
      const body = new SoundBody();
      body.soundMark = 'AmericanEnglishMp3/' + this.queue[this.cursor].word + '_us.mp3';
      const url = await this.api.post<string>('userWordRecord/soundMark', body);
      if (!url) { return; }
      await this.player?.release();
      const player = await media.createAVPlayer();
      this.player = player;
      player.on('stateChange', (state: string) => {
        if (state === 'initialized') { player.prepare().catch(() => {}); }
        if (state === 'prepared') { player.play().catch(() => {}); }
      });
      player.url = url;
    } catch {
      // Pronunciation is optional; keep the current word available if it fails.
    }
  }

  private revealDefinition(): void {
    if (this.revealed || this.busy) { return; }
    this.revealed = true;
    this.execute(() => this.speak());
  }

  async loadLibrary(): Promise<void> {
    this.groups = await this.api.post<LibraryGroup[] | null>('library/pageList') ?? [];
    if (this.groups.length === 0) {
      this.showNotice('暂无可用词库');
    }
  }

  async openBook(book: Book): Promise<void> {
    const body = new BookBody(); body.id = book.id; body.parentCode = book.parentCode;
    const words = await this.api.post<Word[] | null>('library/wordList', body);
    if (!words || words.length === 0) {
      this.showNotice('该词书暂无单词');
      return;
    }
    this.words = words;
    this.selected = [];
    words.forEach((word: Word, index: number) => { if (word.checked) { this.selected.push(index); } });
    this.bookTitle = book.name;
  }
  clear(): void {
    this.api.token = ''; this.loggedIn = false; this.queue = []; this.words = []; this.groups = [];
    this.studySession = undefined; this.studyOwner = ''; this.studySyncPending = false;
    this.studyLoaded = false; this.cursor = 0; this.tab = 0; this.bookTitle = '';
    this.user = { userId: 0, username: '', vip: 0 }; this.player?.release(); this.player = undefined;
  }

  confirmAccountAction(title: string, message: string, confirmLabel: string, work: () => Promise<void>): void {
    this.getUIContext().showAlertDialog({
      title: title,
      message: message,
      primaryButton: { value: '取消', fontColor: $r('app.color.teal'), action: () => {} },
      secondaryButton: { value: confirmLabel, fontColor: $r('app.color.teal'), action: () => { this.execute(work); } }
    });
  }

  openAccountForm(forVip: boolean): void {
    this.accountDialog = new CustomDialogController({
      builder: AccountFormDialog({
        forVip: forVip,
        onSubmit: (value: string) => this.submitAccountForm(forVip, value)
      }),
      alignment: DialogAlignment.Center,
      autoCancel: false,
      onWillDismiss: (action: DismissDialogAction) => {
        if (!this.busy) { action.dismiss(); }
      }
    });
    this.accountDialog.open();
  }

  async submitAccountForm(forVip: boolean, value: string): Promise<void> {
    this.busy = true;
    try {
      if (forVip) {
        const body = new VipBody();
        body.username = value;
        await this.api.post<Object>('user/setting/vip', body);
        this.showNotice(value + ' 设置 VIP 成功');
      } else {
        const body = new FeedbackBody();
        body.userId = this.user.userId;
        body.content = value;
        await this.api.post<Object>('suggest/insert', body);
        this.showNotice('感谢反馈');
      }
    } catch (error) {
      if (this.api.token) { throw error as Error; }
      this.showNotice('登录已过期，请重新登录');
    } finally {
      this.loggedIn = this.api.token.length > 0;
      this.busy = false;
    }
  }

  @Builder
  authView() {
    Column({ space: 16 }) {
      Image('https://lemoncity.oss-cn-shanghai.aliyuncs.com/logo/firefox_word.png').width(66).height(66).margin({ bottom: 16 })
      TextInput({ placeholder: '请输入手机号', text: this.mobile }).height(48).borderRadius(6).backgroundColor($r('app.color.input_surface')).type(InputType.PhoneNumber).onChange((v: string) => { this.mobile = v; })
      if (this.authMode === 1) { TextInput({ placeholder: '请输入用户名', text: this.username }).height(48).borderRadius(6).onChange((v: string) => { this.username = v; }) }
      TextInput({ placeholder: '请输入密码', text: this.password }).height(48).borderRadius(6).backgroundColor($r('app.color.input_surface')).type(InputType.Password).onChange((v: string) => { this.password = v; })
      if (this.authMode !== 0) {
        TextInput({ placeholder: '确认密码', text: this.repeatPassword }).height(48).borderRadius(6).type(InputType.Password).onChange((v: string) => { this.repeatPassword = v; })
        Row({ space: 8 }) {
          TextInput({ placeholder: '验证码', text: this.code }).layoutWeight(1).onChange((v: string) => { this.code = v; })
          Button(this.countdown > 0 ? this.countdown + '秒后重试' : '发送验证码', { type: ButtonType.Normal }).height(36).fontSize(12).padding({ left: 14, right: 14 }).enabled(this.countdown === 0).backgroundColor($r('app.color.teal_tint')).fontColor($r('app.color.teal_text')).borderRadius(10).onClick(() => { this.execute(async () => {
            if (!/^\d{11}$/.test(this.mobile)) { throw new Error('请输入11位手机号'); }
            const body = new MobileBody(); body.mobile = await encrypt(this.mobile);
            await this.api.post<Object>('user/sendCode', body);
            this.countdown = 60;
            this.countdownTimer = setInterval(() => { this.countdown--; if (this.countdown <= 0) { clearInterval(this.countdownTimer); } }, 1000);
            this.showNotice('验证码已发送');
          }); })
        }
      }
      Button(this.authMode === 0 ? '登陆' : this.authMode === 1 ? '注册' : '修改密码').width('100%').height(48).borderRadius(4).backgroundColor($r('app.color.button_login')).margin({ top: 16 }).onClick(() => { this.execute(async () => { await this.authenticate(); }); })
      if (this.authMode === 0) {
        Text('立即注册').fontSize(12).fontColor($r('app.color.text_secondary')).margin({ top: 14 }).onClick(() => { this.privacyRegistration = true; this.showingPrivacy = true; })
        Text('忘记密码').fontSize(12).fontColor($r('app.color.text_secondary')).margin({ top: 14 }).onClick(() => { this.authMode = 2; })
      } else { Text('已有账号去登陆').fontSize(12).fontColor($r('app.color.text_secondary')).onClick(() => { this.authMode = 0; }) }
    }.padding({ left: 40, right: 40, top: 20, bottom: 20 }).width('100%').constraintSize({ minHeight: '90%' }).justifyContent(FlexAlign.Center)
  }
  @Builder
  studyView() {
    Column({ space: 10 }) {
      if (!this.studyLoaded) {
        Text('学习记录尚未加载，请点击重试').fontColor($r('app.color.text_caption')).padding(32).onClick(() => { this.execute(async () => { await this.loadStudy(); }); })
      } else if (this.cursor < this.queue.length) {
        Text(this.queue[this.cursor].word).fontSize(26).fontWeight(FontWeight.Bold).fontColor($r('app.color.study_green')).margin({ top: 8 })
        Row({ space: 12 }) {
          Text('美[' + (this.queue[this.cursor].vocabulary?.usPhonetic ?? '') + ']').fontColor($r('app.color.text_secondary'))
          Image($r('app.media.speaker')).width(36).height(36).padding(6).backgroundColor($r('app.color.speaker_surface'))
            .borderRadius(18).accessibilityText('播放单词发音')
            .hitTestBehavior(HitTestMode.Block)
            .onClick(() => { this.execute(() => this.speak()); })
        }
        if (this.revealed) {
          Row() {
            Text('个人').fontColor($r('app.color.teal')).layoutWeight(1)
            Column({ space: 2 }) {
              Image($r('app.media.edit_definition')).width(30).height(26).padding(4).accessibilityText('编辑释义').onClick(() => { this.translation = this.queue[this.cursor].translation ?? ''; this.editing = !this.editing; })
              Image($r('app.media.dictionary')).width(30).height(26).padding(4).accessibilityText('查词典').onClick(() => { this.dictionaries = !this.dictionaries; })
            }
          }.width('100%')
          if (this.queue[this.cursor].translation) {
            Text(this.queue[this.cursor].translation ?? '').width('100%')
          }
          Text('官方').fontColor($r('app.color.teal')).width('100%')
          Text(officialDefinition(this.queue[this.cursor])).width('100%').fontSize(18)
          Text('例句').fontColor($r('app.color.teal')).width('100%')
          Text((this.queue[this.cursor].vocabulary?.sentence ?? '').replace(/<[^>]+>/g, '')).width('100%')
          Text('短语').fontColor($r('app.color.teal')).width('100%')
          Text(phrases(this.queue[this.cursor])).width('100%')
          if (this.editing) {
            TextArea({ placeholder: '自定义释义', text: this.translation }).onChange((v: string) => { this.translation = v; })
            Row({ space: 20 }) {
              Button('取消', { type: ButtonType.Normal }).height(36).padding({ left: 18, right: 18 }).borderRadius(10).fontSize(12).fontColor($r('app.color.button_secondary_text')).backgroundColor($r('app.color.button_secondary_surface')).onClick(() => { this.editing = false; })
              Button('确定', { type: ButtonType.Normal }).height(36).padding({ left: 20, right: 20 }).backgroundColor($r('app.color.teal_tint')).fontColor($r('app.color.teal_text')).borderRadius(10).onClick(() => { this.execute(async () => { await this.saveTranslation(); this.editing = false; }); })
            }
          }
          if (this.dictionaries) {
            Row({ space: 24 }) {
              ForEach(['金山', '欧路', '有道'], (name: string) => {
                Text(name).fontColor($r('app.color.teal')).onClick(() => {
                  const base = name === '金山' ? 'https://m.iciba.com/' : name === '欧路' ? 'https://dict.eudic.net/mdicts/en/' : 'https://m.youdao.com/dict?le=eng&q=';
                  (getContext(this) as common.UIAbilityContext).startAbility({ action: 'ohos.want.action.viewData', uri: base + encodeURIComponent(this.queue[this.cursor].word) }).catch(() => { this.showNotice('无法打开词典'); });
                  this.dictionaries = false;
                })
              })
            }
          }
        } else {
          Column() { Text('点击查看释义').fontColor($r('app.color.text_muted')) }
            .width('100%').height(180).justifyContent(FlexAlign.Center)
            .onClick(() => { this.revealDefinition(); })
        }
      } else {
        Image($r('app.media.mission_complete')).width(180).height(180).objectFit(ImageFit.Contain).margin({ top: 80 })
        Text('任务完成').fontSize(24).fontColor($r('app.color.teal'))
        if (this.studySyncPending) {
          Text('学习记录已保存在本机，等待上传').fontSize(14).fontColor($r('app.color.text_caption'))
          Button('重试上传', { type: ButtonType.Normal }).height(36).borderRadius(10).fontSize(13)
            .fontColor($r('app.color.teal_text')).backgroundColor($r('app.color.teal_tint'))
            .onClick(() => { this.execute(() => this.syncStudy(), '上传失败，学习记录已保存在本机'); })
        }
      }
    }.padding(16).width('100%')
  }

  @Builder
  studyActions() {
    Row({ space: 10 }) {
      Button('认识')
        .layoutWeight(1).height(38).borderRadius(8)
        .fontColor($r('app.color.study_green')).backgroundColor($r('app.color.surface'))
        .onClick(() => { this.execute(() => this.grade(1), '学习记录处理失败，请重试'); })
      Button('模糊')
        .layoutWeight(1).height(38).borderRadius(8)
        .fontColor($r('app.color.warning_text')).backgroundColor($r('app.color.warning_surface'))
        .onClick(() => { this.execute(() => this.grade(-1), '学习记录处理失败，请重试'); })
      Button('忘记')
        .layoutWeight(1).height(38).borderRadius(8)
        .fontColor($r('app.color.forget_text')).backgroundColor($r('app.color.forget_surface'))
        .onClick(() => { this.execute(() => this.grade(-99), '学习记录处理失败，请重试'); })
    }.width('100%').padding({ left: 12, right: 12, top: 6, bottom: 10 }).enabled(!this.busy)
  }
  @Builder
  settingsRow(title: string, icon: string, danger: boolean = false) {
    Row({ space: 14 }) {
      Text(icon).fontSize(13).fontColor(danger ? $r('app.color.danger_text') : $r('app.color.teal')).width(36).height(36).textAlign(TextAlign.Center).backgroundColor(danger ? $r('app.color.danger_surface') : $r('app.color.teal_tint')).borderRadius(10)
      Text(title).fontSize(16).fontColor(danger ? $r('app.color.danger_text') : $r('app.color.text_primary')).layoutWeight(1)
      Text('›').fontSize(22).fontColor($r('app.color.text_chevron'))
    }.width('100%').padding(10).backgroundColor($r('app.color.surface')).borderRadius(14)
  }
  @Builder
  libraryView() {
    Column({ space: 16 }) {
      Row() {
        Text(this.bookTitle ? '单词列表' : '词库').fontSize(23)
        Blank()
        Button(this.bookTitle ? '返回词库' : '刷新', { type: ButtonType.Normal })
          .height(36).padding({ left: 14, right: 14 }).borderRadius(10).fontSize(12)
          .fontColor($r('app.color.teal')).backgroundColor($r('app.color.teal_tint'))
          .onClick(() => {
            this.bookTitle = '';
            this.execute(() => this.loadLibrary(), '词库加载失败，请重试');
          })
      }.width('100%')
      if (this.bookTitle) {
        Button('全选', { type: ButtonType.Normal }).height(36).padding({ left: 18, right: 18 }).borderRadius(10).fontSize(12).fontColor($r('app.color.button_secondary_text')).backgroundColor($r('app.color.button_secondary_surface')).onClick(() => { this.selected = this.words.map((word: Word, index: number) => index); })
        ForEach(this.words, (word: Word, index: number) => {
          Row() {
            Checkbox().select(this.selected.includes(index)).onChange((v: boolean) => { this.selected = v ? this.selected.concat([index]) : this.selected.filter((i: number) => i !== index); })
            Text(word.word).fontSize(20)
          }.width('100%')
        })
        Button('保存', { type: ButtonType.Normal }).height(38).padding({ left: 24, right: 24 }).borderRadius(12).fontSize(13).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal_text')).backgroundColor($r('app.color.teal_tint')).enabled(this.selected.length > 0).onClick(() => { this.execute(async () => {
          const chosen = this.selected.map((index: number) => { const word = this.words[index]; word.checked = true; return word; });
          const result = await this.api.post<number>('library/saveCheckedWord', chosen);
          if (result === -1 || result === -2) { throw new Error(result === -1 ? '已超过会员单词额度' : '已超过最大单词上限'); }
          this.bookTitle = ''; this.tab = 0; await this.loadStudy(true);
        }, '添加单词失败，请重试'); })
      } else {
        ForEach(this.groups, (group: LibraryGroup) => {
          Row({ space: 12 }) {
            Text('▤').fontSize(23).fontColor($r('app.color.teal')).width(42).height(42).textAlign(TextAlign.Center).backgroundColor($r('app.color.teal_tint')).borderRadius(12)
            Column({ space: 4 }) {
              Text(group.desc).fontSize(17).fontWeight(FontWeight.Medium).fontColor($r('app.color.text_primary')).width('100%')
              Text((group.subLibrary?.length ?? 0) + ' 本词书').fontSize(12).fontColor($r('app.color.text_caption')).width('100%')
            }.layoutWeight(1)
            Text(this.expanded.includes(group.id) ? '−' : '+').fontSize(22).fontColor($r('app.color.teal'))
          }.width('100%').padding(16).backgroundColor($r('app.color.surface')).borderRadius(16).onClick(() => { this.expanded = this.expanded.includes(group.id) ? this.expanded.filter((id: number) => id !== group.id) : this.expanded.concat([group.id]); })
          if (this.expanded.includes(group.id)) {
            ForEach(group.subLibrary ?? [], (book: Book) => {
              Row() {
                Text(book.name).fontSize(16).fontColor($r('app.color.book_text')).layoutWeight(1)
                Text('›').fontColor($r('app.color.text_chevron')).fontSize(20)
              }.width('100%').padding({ left: 20, right: 20, top: 16, bottom: 16 })
                .backgroundColor($r('app.color.surface')).borderRadius(12)
                .onClick(() => { this.execute(() => this.openBook(book), '词书加载失败，请重试'); })
            })
          }
        })
      }
    }.padding(20).width('100%').constraintSize({ minHeight: '100%' }).backgroundColor($r('app.color.section_background'))
  }
  @Builder
  accountView() {
    Column({ space: 10 }) {
      Text('我的').fontSize(23).fontWeight(FontWeight.Bold).fontColor($r('app.color.text_primary')).width('100%')
      Row({ space: 18 }) {
        Image(this.user.avatar || 'https://lemoncity.oss-cn-shanghai.aliyuncs.com/avatar/avater01.png').width(52).height(52).borderRadius(26)
        Column({ space: 10 }) {
          Text(this.user.name || this.user.username || '我的账号').fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.text_primary')).width('100%')
          Text(this.user.vip === 0 ? '普通用户' : 'VIP').fontSize(12).fontColor($r('app.color.teal')).padding({ left: 10, right: 10, top: 4, bottom: 4 }).backgroundColor($r('app.color.vip_badge_surface')).borderRadius(12)
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      }.width('100%').padding(16).backgroundColor($r('app.color.profile_surface')).borderRadius(20).margin({ bottom: 8 })
      Row({ space: 14 }) {
        Text('☾').fontSize(16).fontColor($r('app.color.teal')).width(36).height(36)
          .textAlign(TextAlign.Center).backgroundColor($r('app.color.teal_tint')).borderRadius(10)
        Text('黑夜模式').fontSize(16).fontColor($r('app.color.text_primary')).layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.darkAppearance })
          .accessibilityText('黑夜模式').selectedColor($r('app.color.button_primary'))
          .enabled(!this.appearanceChanging)
          .onChange((dark: boolean) => { this.changeAppearance(dark); })
      }.width('100%').padding(10).backgroundColor($r('app.color.surface')).borderRadius(14)
      Row() { this.settingsRow('用户意见', '✎') }.width('100%').onClick(() => { this.openAccountForm(false); })
      if (this.user.vip === 8) {
        Row() { this.settingsRow('设置 VIP', '☆') }.width('100%').onClick(() => { this.openAccountForm(true); })
      }
      Row() { this.settingsRow('会员说明', '☆') }.width('100%').onClick(() => { this.showingVIP = true; })
      Row() { this.settingsRow('隐私政策', '◇') }.width('100%').onClick(() => { this.showingPrivacy = true; })
      Row() { this.settingsRow('登出', '↗') }.width('100%').onClick(() => {
        this.confirmAccountAction('退出登录', '确定退出当前账号吗？', '确认登出', async () => {
          await this.api.post<Object>('user/logout');
          await this.api.saveToken('');
          this.clear();
        });
      })
      Row() { this.settingsRow('注销用户', '−', true) }.width('100%').onClick(() => {
        this.confirmAccountAction('注销账号', '注销将删除账号，是否继续？', '确认注销', async () => {
          const body = new RemoveBody();
          body.id = this.user.userId;
          await this.api.post<Object>('user/removal', body);
          await this.api.saveToken('');
          if (this.studyStore) {
            try {
              const owner = await this.studyStore.ownerKey(this.api.baseURL, body.id);
              await this.studyStore.removeSession(owner);
              await this.studyStore.removeIdentity();
            } catch {
              console.warn('Could not remove local study progress after account deletion');
            }
          }
          this.clear();
        });
      })
    }.padding(20).width('100%').constraintSize({ minHeight: '100%' }).backgroundColor($r('app.color.section_background'))
  }

  backArrowPath(): string {
    // Path coordinates use physical pixels, while the icon size uses vp.
    const unit = this.getUIContext().vp2px(1);
    return `M${31 * unit} ${20 * unit} H${9 * unit} ` +
      `M${17 * unit} ${12 * unit} L${9 * unit} ${20 * unit} L${17 * unit} ${28 * unit}`;
  }

  @Builder
  backHeader(onBack: () => void) {
    Row() {
      Button({ type: ButtonType.Normal }) {
        Path().width(40).height(40).commands(this.backArrowPath())
          .fill(Color.Transparent).stroke($r('app.color.back_icon')).strokeWidth(2)
          .strokeLineCap(LineCapStyle.Round).strokeLineJoin(LineJoinStyle.Round)
      }.width(52).height(52).backgroundColor(Color.Transparent)
        .accessibilityText('返回').onClick(onBack)
    }.width('100%').height(56).padding({ left: 8 }).justifyContent(FlexAlign.Start)
  }

  @Builder
  navigationButton(tabIndex: number, label: string, icon: Resource, onTap: () => void) {
    Button({ type: ButtonType.Normal }) {
      Stack({ alignContent: Alignment.Center }) {
        Image(icon).width(30).height(30)
        if (tabIndex === 0 && this.studyLoaded) {
          Text((this.queue.length - this.cursor).toString())
            .constraintSize({ minWidth: 16 }).height(16).padding({ left: 4, right: 4 })
            .fontSize(10).fontWeight(FontWeight.Medium).textAlign(TextAlign.Center)
            .fontColor($r('app.color.teal_text')).backgroundColor($r('app.color.teal_tint')).borderRadius(8)
            .position({ x: '50%', y: 3 }).translate({ x: 11 })
            .hitTestBehavior(HitTestMode.None)
        }
      }.width('100%').height(38)
    }.accessibilityText(tabIndex === 0 && this.studyLoaded
      ? label + '，剩余 ' + (this.queue.length - this.cursor) + ' 个单词' : label)
      .backgroundColor(Color.Transparent)
      .accessibilitySelected(this.tab === tabIndex).height(38).layoutWeight(1)
      .onClick(onTap)
  }

  @Builder
  pageContent() {
    Column() {
      if (this.showingVIP) {
        this.backHeader(() => { this.showingVIP = false; })
        Scroll() { Column({ space: 24 }) {
          Text('支付宝二维码').fontSize(24)
          Image($r('app.media.vip_qrcode')).width(280).height(280).objectFit(ImageFit.Contain)
          Text('请在支付备注中填写用户名，一个工作日左右开通。如未开通，请联系QQ客服：1760612965')
          Text('单词年度VIP ¥88\n听力与单词年度双VIP ¥158')
          Text('以上内容沿用原项目会员说明。')
        }.padding(24) }.layoutWeight(1)
      } else if (this.showingPrivacy) {
        this.backHeader(() => {
          this.showingPrivacy = false;
          this.privacyRegistration = false;
        })
        Scroll() { Text(privacyText).fontSize(12).padding(16) }.layoutWeight(1).scrollBar(BarState.Off)
        if (this.privacyRegistration) {
          Row({ space: 24 }) {
            Button('拒绝', { type: ButtonType.Normal }).height(36).padding({ left: 18, right: 18 }).borderRadius(10).fontSize(12).fontColor($r('app.color.button_secondary_text')).backgroundColor($r('app.color.button_secondary_surface')).onClick(() => { this.showingPrivacy = false; this.privacyRegistration = false; })
            Button('同意', { type: ButtonType.Normal }).height(36).padding({ left: 20, right: 20 }).backgroundColor($r('app.color.teal_tint')).fontColor($r('app.color.teal_text')).borderRadius(10).onClick(() => { this.agreed = true; this.authMode = 1; this.showingPrivacy = false; this.privacyRegistration = false; })
          }.padding(16)
        }
      } else {
        if (this.busy) { LoadingProgress().width(32).height(32) }
        if (this.ready && !this.busy && this.loggedIn && this.tab === 0 &&
          this.studyLoaded && !this.revealed && this.cursor < this.queue.length) {
          Scroll() { this.studyView() }
            .layoutWeight(1).width('100%').scrollBar(BarState.Off)
            .onClick(() => { this.revealDefinition(); })
        } else {
          Scroll() {
            Column() {
              if (!this.ready || this.busy) {
                Column() { LoadingProgress().width(32).height(32).color($r('app.color.teal')) }.width('100%').height(400).justifyContent(FlexAlign.Center)
              } else if (!this.loggedIn) { this.authView() }
              else if (this.tab === 0) { this.studyView() }
              else if (this.tab === 1) { this.libraryView() }
              else { this.accountView() }
            }.width('100%').enabled(this.ready && !this.busy)
          }.layoutWeight(1).width('100%').scrollBar(BarState.Off)
        }
        if (this.loggedIn) {
          if (this.tab === 2) {
            Text('官网：www.redfox18.com').fontSize(12).fontColor($r('app.color.text_subtle'))
              .width('100%').height(26).textAlign(TextAlign.Center).backgroundColor($r('app.color.section_background'))
          } else if (this.tab === 1 && !this.bookTitle) {
            Text('自定义词书网址：http://47.97.107.100:8055').fontSize(11).fontColor($r('app.color.text_caption'))
              .width('100%').height(36).textAlign(TextAlign.Center).backgroundColor($r('app.color.section_background'))
          }
          if (this.tab === 0 && this.studyLoaded && this.cursor < this.queue.length) {
            this.studyActions()
          }
          Row({ space: 10 }) {
            this.navigationButton(0, '单词', $r('app.media.nav_study'), () => {
              this.tab = 0;
              this.execute(() => this.loadStudy());
            })
            this.navigationButton(1, '词库', $r('app.media.nav_library'), () => {
              this.tab = 1;
              this.execute(() => this.loadLibrary(), '词库加载失败，请重试');
            })
            this.navigationButton(2, '我的', $r('app.media.nav_account'), () => {
              this.tab = 2;
              this.execute(async () => { this.user = await this.api.post<User>('user/info'); });
            })
          }.width('100%').padding({ left: 12, right: 12, top: 6, bottom: 12 })
            .backgroundColor($r('app.color.navigation_background')).expandSafeArea([SafeAreaType.SYSTEM], [SafeAreaEdge.BOTTOM])
            .enabled(!this.busy)
        }
      }
    }.height('100%').width('100%')
  }

  build() {
    Stack({ alignContent: Alignment.Top }) {
      Column() {}.width('100%').height('100%')
        .backgroundColor(this.loggedIn && this.tab === 0 && !this.showingPrivacy && !this.showingVIP ? $r('app.color.study_background') : $r('app.color.page_background'))
        .expandSafeArea([SafeAreaType.SYSTEM], [SafeAreaEdge.TOP, SafeAreaEdge.BOTTOM])
        .hitTestBehavior(HitTestMode.None)
      this.pageContent()
      if (this.notice) {
        Row() {
          Text(this.notice).width('100%').fontSize(14).fontColor($r('app.color.text_primary'))
            .padding(14).backgroundColor($r('app.color.notice_surface')).borderRadius(12)
            .shadow({ radius: 12, color: $r('app.color.notice_shadow'), offsetY: 4 })
        }.width('100%').padding({ left: 16, right: 16, top: 8 })
          .hitTestBehavior(HitTestMode.None)
          .transition(TransitionEffect.move(TransitionEdge.TOP).animation({ duration: 220, curve: Curve.EaseOut }))
      }
    }.width('100%').height('100%')
  }
}
