package org.codeperch.analysis.core;

/** 在已绑定项目的模块及其附加 sources 中解析；不保存归档的机器路径。 */
public record LibraryOrigin(String module, String artifact, String entrySha256) {
    public LibraryOrigin {
        if (module == null
                || !module.matches("[\\p{L}\\p{N}_.-]{1,128}")
                || artifact == null
                || !artifact.matches("[\\p{L}\\p{N}_. -]+(:[\\p{L}\\p{N}_. -]+){0,4}")
                || artifact.length() > 192
                || artifact.isBlank()
                || entrySha256 == null
                || !entrySha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("UNBOUND_LIBRARY");
    }
}
