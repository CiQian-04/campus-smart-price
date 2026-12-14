SET NAMES utf8mb4;

INSERT INTO t_meet_place (campus, name)
SELECT campuses.campus, locations.name
FROM (
    SELECT '马尾校区' AS campus UNION ALL SELECT '连江校区'
) campuses
CROSS JOIN (
    SELECT '学生服务中心' AS name UNION ALL SELECT '快递站' UNION ALL SELECT '食堂正门'
) locations
WHERE NOT EXISTS (
    SELECT 1 FROM t_meet_place existing
    WHERE existing.campus = campuses.campus AND existing.name = locations.name
);
