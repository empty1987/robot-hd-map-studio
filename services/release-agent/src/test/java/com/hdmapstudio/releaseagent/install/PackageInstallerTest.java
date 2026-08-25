package com.hdmapstudio.releaseagent.install;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PackageInstaller 单元测试(M3-B Task 9 Step 7)。
 *
 * <p>用 @TempDir 隔离安装目录,验证版本化文件常驻 + current.osm 原子替换 + 回滚恢复。
 */
class PackageInstallerTest {

    @TempDir
    Path installDir;

    @Test
    @DisplayName("安装:写入版本化文件并原子替换 current.osm")
    void install_writesVersionedAndCurrent() {
        PackageInstaller installer = new PackageInstaller(installDir.toString());
        UUID pkgId = UUID.randomUUID();

        installer.install(pkgId, "osm-content".getBytes());

        assertThat(installDir.resolve(pkgId + ".osm")).exists().hasContent("osm-content");
        assertThat(installDir.resolve("current.osm")).hasContent("osm-content");
    }

    @Test
    @DisplayName("回滚:current.osm 恢复为前序稳定版")
    void rollback_restoresPreviousStable() {
        PackageInstaller installer = new PackageInstaller(installDir.toString());
        UUID previous = UUID.randomUUID();
        UUID current = UUID.randomUUID();
        installer.install(previous, "prev-osm".getBytes());
        installer.install(current, "curr-osm".getBytes());

        installer.rollback(previous);

        assertThat(installDir.resolve("current.osm")).hasContent("prev-osm");
        // 前序版本文件仍常驻(回滚源)
        assertThat(installDir.resolve(previous + ".osm")).exists();
    }

    @Test
    @DisplayName("回滚:无前序稳定版时删除 current.osm")
    void rollback_removesCurrentWhenNoPrevious() {
        PackageInstaller installer = new PackageInstaller(installDir.toString());
        installer.install(UUID.randomUUID(), "osm".getBytes());

        installer.rollback(null);

        assertThat(installDir.resolve("current.osm")).doesNotExist();
    }

    @Test
    @DisplayName("回滚:前序版本文件不存在时安全降级删除 current")
    void rollback_fallsBackWhenPreviousMissing() {
        PackageInstaller installer = new PackageInstaller(installDir.toString());
        installer.install(UUID.randomUUID(), "osm".getBytes());

        // previousStablePackageId 指向不存在的版本(首次发布后该 previous 为 null,此处模拟边缘场景)
        installer.rollback(UUID.randomUUID());

        assertThat(installDir.resolve("current.osm")).doesNotExist();
    }
}
