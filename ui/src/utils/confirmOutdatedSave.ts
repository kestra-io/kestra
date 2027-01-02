import {h} from "vue";
import {ElMessageBox} from "element-plus";

/** Asks before a namespace file save overwrites a revision saved from elsewhere since the file was opened. */
export function confirmOutdatedFileSave(t: (key: string) => string, path: string): Promise<boolean> {
    const key = "outdated revision save confirmation";
    return ElMessageBox({
        title: t(`${key}.update.title`),
        message: () => h("p", null, `${path}: ${t(`${key}.update.description`)} ${t(`${key}.confirm`)}`),
        showCancelButton: true,
        confirmButtonText: t("ok"),
        cancelButtonText: t("cancel"),
        center: false,
        showClose: false,
    }).then(() => true).catch(() => false);
}
