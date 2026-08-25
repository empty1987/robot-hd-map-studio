package com.hdmapstudio.releaseagent.storage;

/**
 * 候选包 .osm 文件拉取抽象(M3-B Task 9)。
 *
 * <p>release-agent 需 osm 文件本体做哈希校验(SHA256 == manifest.lanelet2Sha256)与原子安装。
 * 生产实现 {@link MinioPackageStorage} 从对象存储拉取;测试用内存桩注入已知字节,保持轻量。
 */
public interface PackageStorage {

    /** 按 osmObjectKey 拉取 .osm 文件字节。不存在或失败抛 RuntimeException。 */
    byte[] fetch(String osmObjectKey);
}
