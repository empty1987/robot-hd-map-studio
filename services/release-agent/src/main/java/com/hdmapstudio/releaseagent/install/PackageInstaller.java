package com.hdmapstudio.releaseagent.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 路径级原子安装与回滚(M3-B Task 9)。
 *
 * <p>候选 .osm 写入 {@code <install-dir>/<mapPackageId>.osm}(各版本文件常驻,供回滚),
 * {@code current.osm} 用临时文件 + {@code ATOMIC_MOVE + REPLACE_EXISTING} 原子替换,
 * 指向当前稳定版。回滚时从 {@code <previousStablePackageId>.osm} 恢复 current.osm。
 *
 * <p>采用原子文件替换而非软链:软链创建在 Windows 需特权,会阻断本机测试;ATOMIC_MOVE
 * 在 POSIX 上原子、在 Windows 上退化为 REPLACE_EXISTING(仍保证最终一致)。生产部署到
 * Linux 容器后,可优化为软链(留 TODO)。
 */
@Component
public class PackageInstaller {

    private static final Logger log = LoggerFactory.getLogger(PackageInstaller.class);
    private static final String CURRENT = "current.osm";
    private static final String TMP = "current.osm.tmp";

    private final Path installDir;

    public PackageInstaller(@Value("${hdmap.release.install-dir:/var/maps}") String installDir) {
        this.installDir = Path.of(installDir);
        try {
            Files.createDirectories(this.installDir);
        } catch (IOException e) {
            throw new IllegalStateException("创建安装目录失败: " + this.installDir, e);
        }
    }

    /**
     * 写候选 .osm 到版本化路径,原子替换 current.osm。
     *
     * @param mapPackageId 候选包 ID(版本化文件名)
     * @param osmBytes     .osm 文件字节
     * @return current.osm 路径
     */
    public Path install(UUID mapPackageId, byte[] osmBytes) {
        try {
            Path versioned = installDir.resolve(mapPackageId + ".osm");
            Files.write(versioned, osmBytes);
            Path current = atomicReplaceCurrent(versioned);
            log.info("安装完成 mapPackageId={} current={}", mapPackageId, current);
            return current;
        } catch (IOException e) {
            throw new IllegalStateException("安装失败 mapPackageId=" + mapPackageId, e);
        }
    }

    /**
     * 回滚:current.osm 恢复为 previousStablePackageId 版本(若存在);无前序稳定版则删除 current.osm。
     *
     * @param previousStablePackageId 前序稳定包 ID(可为 null,表示首次发布无前序)
     */
    public void rollback(UUID previousStablePackageId) {
        try {
            if (previousStablePackageId != null) {
                Path previous = installDir.resolve(previousStablePackageId + ".osm");
                if (Files.exists(previous)) {
                    atomicReplaceCurrent(previous);
                    log.info("回滚到 previousStablePackageId={}", previousStablePackageId);
                    return;
                }
                log.warn("回滚源不存在,删除 current previousStablePackageId={}", previousStablePackageId);
            }
            Files.deleteIfExists(installDir.resolve(CURRENT));
            log.info("无前序稳定版,已删除 current");
        } catch (IOException e) {
            throw new IllegalStateException("回滚失败 previousStablePackageId=" + previousStablePackageId, e);
        }
    }

    /** 原子替换 current.osm:先 copy 源到 tmp,再 ATOMIC_MOVE tmp → current(REPLACE_EXISTING)。 */
    private Path atomicReplaceCurrent(Path source) throws IOException {
        Path current = installDir.resolve(CURRENT);
        Path tmp = installDir.resolve(TMP);
        Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(tmp, current, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return current;
    }
}
