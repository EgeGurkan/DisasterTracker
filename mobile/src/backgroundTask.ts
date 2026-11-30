// Uygulama kapalıyken periyodik deprem taraması. Görev tanımı modül yüklenirken yapılmalı (index.ts içe aktarır).
import * as BackgroundTask from 'expo-background-task';
import * as TaskManager from 'expo-task-manager';
import { runQuakeCheck } from './quakeWatch';

export const QUAKE_TASK = 'afet-quake-check';

TaskManager.defineTask(QUAKE_TASK, async () => {
  try {
    await runQuakeCheck();
    return BackgroundTask.BackgroundTaskResult.Success;
  } catch {
    return BackgroundTask.BackgroundTaskResult.Failed;
  }
});

export async function registerQuakeTask(): Promise<void> {
  try {
    if ((await BackgroundTask.getStatusAsync()) !== BackgroundTask.BackgroundTaskStatus.Available) return;
    if (await TaskManager.isTaskRegisteredAsync(QUAKE_TASK)) return;
    await BackgroundTask.registerTaskAsync(QUAKE_TASK, { minimumInterval: 15 });
  } catch { /* desteklenmiyorsa yalnız ön planda çalışır */ }
}
