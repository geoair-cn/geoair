-- 只读验收：所有样本均在 VALUES 中构造，不创建表，不修改源数据。
WITH samples(feature_id, label, wkt) AS (
    VALUES
    ('concave', '同名区域', 'POLYGON((0 0,8 0,8 2,2 2,2 8,0 8,0 0))'),
    ('hole', '同名区域', 'POLYGON((0 0,12 0,12 12,0 12,0 0),(3 3,3 9,9 9,9 3,3 3))'),
    ('multi', '多面', 'MULTIPOLYGON(((0 0,2 0,2 2,0 2,0 0)),((10 0,16 0,16 6,10 6,10 0)))')
), geometries AS (
    SELECT feature_id, label, ST_GeomFromText(wkt, 4490) AS geom FROM samples
), derived AS (
    SELECT *, ST_PointOnSurface(geom) AS point, ST_Boundary(geom) AS boundary FROM geometries
)
SELECT feature_id, label, ST_IsValid(geom) AS source_valid,
       ST_Contains(geom, point) AS point_strictly_inside,
       ST_NumGeometries(point) AS point_count, ST_SRID(point) AS point_srid,
       ST_GeometryType(boundary) AS boundary_type,
       ST_NumGeometries(boundary) AS boundary_components,
       ST_AsText(point) AS point_wkt, encode(ST_AsBinary(point), 'hex') AS point_wkb_hex
FROM derived ORDER BY feature_id;

WITH source AS (
    SELECT ST_GeomFromText('POLYGON((-5 -5,5 -5,5 5,-5 5,-5 -5),(-2 -2,-2 2,2 2,2 -2,-2 -2))', 3857) AS geom,
           ST_MakeEnvelope(-10, -10, 0, 10, 3857) AS box
), checks AS (
    SELECT ST_Intersection(ST_Boundary(geom), box) AS real_edges,
           ST_Boundary(ST_Intersection(geom, box)) AS cut_edges FROM source
)
SELECT ST_Length(real_edges) AS true_boundary_length,
       ST_Length(cut_edges) AS boundary_after_clipping_length,
       ST_Length(ST_Difference(cut_edges, real_edges)) AS false_cut_edge_length,
       ST_AsText(ST_LineInterpolatePoint(ST_GeomFromText('LINESTRING(0 0,2 0,2 8)', 4490), 0.5)) AS length_midpoint,
       ST_X(ST_Transform(ST_SetSRID(ST_Point(114, 30), 4490), 3857)) AS projected_x,
       ST_Y(ST_Transform(ST_SetSRID(ST_Point(114, 30), 4490), 3857)) AS projected_y,
       PostGIS_Lib_Version() AS postgis_version
FROM checks;
