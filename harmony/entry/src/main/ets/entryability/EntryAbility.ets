import { UIAbility } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { applyAppearance, readDarkAppearance } from '../model/Appearance';

export default class EntryAbility extends UIAbility {
  onWindowStageCreate(stage: window.WindowStage): void {
    this.loadPage(stage).catch(() => { console.error('Could not initialize the main page'); });
  }

  private async loadPage(stage: window.WindowStage): Promise<void> {
    const dark = await readDarkAppearance(this.context).catch(() => false);
    AppStorage.setOrCreate('darkAppearance', dark);
    await stage.loadContent('pages/Index');
    await applyAppearance(this.context, dark);
  }
}
