package io.earthplatform.geography.globe;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Overture building or part. Heights are rounded metres. Empty strings and zero mean unknown. */
public record BuildingDetails(String id, String parentId, boolean hasParts, String kind, String subtype,
                              int height, int floors, String facadeColor, String facadeMaterial,
                              String roofShape, String roofColor, String roofMaterial, int roofHeight,
                              List<String> datasets) {
    public BuildingDetails {
        id = Objects.requireNonNullElse(id, "");
        parentId = Objects.requireNonNullElse(parentId, "");
        kind = normalized(kind);
        subtype = normalized(subtype);
        facadeColor = normalized(facadeColor);
        facadeMaterial = normalized(facadeMaterial);
        roofShape = normalized(roofShape);
        roofColor = normalized(roofColor);
        roofMaterial = normalized(roofMaterial);
        datasets = datasets.stream().distinct().sorted().toList();
    }

    private static String normalized(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    /** Buildings theme credits for the in-game notice and saved worlds. */
    public static final String CREDIT = """
            Buildings adapted from © Overture Maps Foundation https://docs.overturemaps.org/attribution/#buildings
            Open Database License (ODbL 1.0) https://opendatacommons.org/licenses/odbl/1-0/
            © OpenStreetMap contributors (ODbL 1.0) https://www.openstreetmap.org/copyright
            Microsoft Global ML Building Footprints (ODbL 1.0) https://github.com/microsoft/GlobalMLBuildingFootprints
            USGS 3D Elevation Program (3DEP, public domain) https://www.usgs.gov/3d-elevation-program
            Contains information licensed under the Open Government Licence – Vancouver https://opendata.vancouver.ca/pages/licence/ from the City of Vancouver, BC, Canada https://opendata.vancouver.ca/pages/home/
            Creative Commons Attribution 4.0 (CC BY 4.0) https://creativecommons.org/licenses/by/4.0/
            Esri Community Maps contributors (CC BY 4.0) https://communitymaps.arcgis.com/home/
            Google Open Buildings (CC BY 4.0) https://arxiv.org/abs/2107.12283
            Qian Shi, et al. A First High-quality Vector Data of Buildings in East Asian Countries Based on a Comprehensive Large-scale Mapping Framework. Zenodo, 22 July 2023. https://doi.org/10.5281/zenodo.8174931 (CC BY 4.0)
            Work derived from BTN 2024 ign.es https://www.ign.es/ (Instituto Geográfico Nacional, IGN Spain, CC BY 4.0)
            """;
}
