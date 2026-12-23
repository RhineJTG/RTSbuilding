package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 一次后台请求的结果，只发布文件名索引、标题批次或单个文件，不携带客户端物品和翻译。 */
record BlueprintLibraryLoadResult(
        long generation,
        Path path,
        String fileName,
        long fileRevision,
        RtsBlueprint blueprint,
        BlueprintMaterialAnalysis materialAnalysis,
        String error,
        List<Path> index,
        Map<String, String> titles,
        String scanError) {

    static BlueprintLibraryLoadResult entry(
            long generation,
            Path path,
            String fileName,
            long fileRevision,
            RtsBlueprint blueprint) {
        return new BlueprintLibraryLoadResult(
                generation, path, fileName, fileRevision, blueprint,
                BlueprintMaterialAnalysis.analyze(blueprint), "", null, null, "");
    }

    static BlueprintLibraryLoadResult error(
            long generation,
            Path path,
            String fileName,
            long fileRevision,
            String error) {
        return new BlueprintLibraryLoadResult(
                generation, path, fileName, fileRevision, null, null, error, null, null, "");
    }

    static BlueprintLibraryLoadResult index(long generation, List<Path> paths, String scanError) {
        return new BlueprintLibraryLoadResult(
                generation, null, "", 0L, null, null, "", paths, null, scanError);
    }

    static BlueprintLibraryLoadResult titles(long generation, Map<String, String> titles) {
        return new BlueprintLibraryLoadResult(
                generation, null, "", 0L, null, null, "", null, titles, "");
    }
}
