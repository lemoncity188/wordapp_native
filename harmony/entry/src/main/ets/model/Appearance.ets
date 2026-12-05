import { common, ConfigurationConstant } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { window } from '@kit.ArkUI';

const APPEARANCE_PREFERENCES = 'panda_appearance';
const DARK_MODE_KEY = 'darkMode';

export async function readDarkAppearance(context: common.UIAbilityContext): Promise<boolean> {
  const settings = await preferences.getPreferences(context, { name: APPEARANCE_PREFERENCES });
  return (await settings.get(DARK_MODE_KEY, false)) === true;
}

export async function saveDarkAppearance(context: common.UIAbilityContext, dark: boolean): Promise<void> {
  const settings = await preferences.getPreferences(context, { name: APPEARANCE_PREFERENCES });
  await settings.put(DARK_MODE_KEY, dark);
  await settings.flush();
}

export async function applyAppearance(context: common.UIAbilityContext, dark: boolean): Promise<void> {
  context.getApplicationContext().setColorMode(dark
    ? ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    : ConfigurationConstant.ColorMode.COLOR_MODE_LIGHT);
  try {
    const mainWindow = await window.getLastWindow(context);
    const contentColor = dark ? '#E5EEE9' : '#1A1A1A';
    await mainWindow.setWindowSystemBarProperties({
      statusBarContentColor: contentColor,
      navigationBarContentColor: contentColor
    });
  } catch {
    console.warn('Could not update the appearance of the system bars');
  }
}
