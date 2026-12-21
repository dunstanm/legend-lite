SELECT `t22`.`s` AS `s`, `t22`.`k` AS `k`, `t22`.`it` AS `it`, `t22`.`done` AS `done`, `t22`.`v` AS `v`
FROM (
  WITH RECURSIVE __WALK0 AS (SELECT `t0`.`s` AS `s`, `t0`.`k` AS `k`, `t0`.`v` AS `v`, `t0`.`v` AS `vp`, 0.0E0 AS `pp`, 0L AS `it`, 0L AS `done`
    FROM `seed_x` AS `t0`
    UNION ALL
    SELECT `t20`.`s` AS `s`, `t20`.`k` AS `k`, CASE WHEN `t20`.`k` = 0L THEN 0.0E0 WHEN (`t20`.`done` IS DISTINCT FROM 0L) THEN `t20`.`v` ELSE (1.0E0 - CASE WHEN `t20`.`it` > 0L AND `t20`.`den` > 1.0E-30 THEN greatest(-5.0E0, least(5.0E0, CASE WHEN `t20`.`den` = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t20`.`num` AS DOUBLE) / CAST(`t20`.`den` AS DOUBLE)) END)) ELSE 0.0E0 END) * (`t20`.`v` + `t20`.`pv`) + CASE WHEN `t20`.`it` > 0L AND `t20`.`den` > 1.0E-30 THEN greatest(-5.0E0, least(5.0E0, CASE WHEN `t20`.`den` = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t20`.`num` AS DOUBLE) / CAST(`t20`.`den` AS DOUBLE)) END)) ELSE 0.0E0 END * (`t20`.`vp` + `t20`.`pp`) END AS `v`, CASE WHEN (`t20`.`done` IS DISTINCT FROM 0L) THEN `t20`.`vp` ELSE `t20`.`v` END AS `vp`, CASE WHEN (`t20`.`done` IS DISTINCT FROM 0L) THEN `t20`.`pp` ELSE `t20`.`pv` END AS `pp`, CASE WHEN (`t20`.`done` IS DISTINCT FROM 0L) THEN `t20`.`it` ELSE `t20`.`it` + 1L END AS `it`, CASE WHEN (`t20`.`done` IS DISTINCT FROM 0L) THEN `t20`.`done` WHEN `t20`.`maxp` >= 0.0E0 AND `t20`.`maxp` <= 1.0E-13 THEN 1L WHEN NOT `t20`.`maxp` >= 0.0E0 THEN -1L ELSE 0L END AS `done`
    FROM (
      SELECT *, CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t19`.`p` END AS `pv`, MAX(abs(CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t19`.`p` END)) OVER (PARTITION BY `t2`.`s`) AS `maxp`, SUM(CASE WHEN `t2`.`k` >= 1L THEN CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t19`.`p` END * (CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t19`.`p` END - `t2`.`pp`) ELSE 0.0E0 END) OVER (PARTITION BY `t2`.`s`) AS `num`, SUM(CASE WHEN `t2`.`k` >= 1L THEN (CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t19`.`p` END - `t2`.`pp`) * (CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t19`.`p` END - `t2`.`pp`) ELSE 0.0E0 END) OVER (PARTITION BY `t2`.`s`) AS `den`
      FROM (
        SELECT *
        FROM __WALK0 AS `t1`
        WHERE `t1`.`done` = 0L AND `t1`.`it` < 40L
      ) AS `t2`
      LEFT OUTER JOIN (
        SELECT `t18`.`s` AS `ps`, `t18`.`i` + 1L AS `pk`, `t18`.`p` AS `p`
        FROM (
          SELECT `t16`.`s` AS `s`, `t17`.`i` AS `i`, SUM(0.0E0 - `t17`.`h` * `t16`.`f`) AS `p`
          FROM (
            SELECT `t5`.`s` AS `s`, `t3`.`eq_id` AS `eq_id`, `t3`.`k0` + `t3`.`k1` * `t5`.`q` + `t15`.`tv` AS `f`
            FROM `eqs` AS `t3`
            JOIN (
              SELECT `t4`.`s` AS `s`, `t4`.`eq_id` AS `qeq`, `t4`.`q` AS `q`
              FROM `scen_q` AS `t4`
            ) AS `t5` ON `t3`.`eq_id` = `t5`.`qeq`
            JOIN (
              SELECT `t14`.`ss` AS `ts`, `t14`.`eq_id` AS `teq`, `t14`.`te` AS `tv`
              FROM (
                SELECT `t9`.`ss` AS `ss`, `t11`.`eq_id` AS `eq_id`, SUM((`t11`.`c0` + `t11`.`c1` * `t13`.`q`) * exp(`t9`.`es`)) AS `te`
                FROM (
                  SELECT `t8`.`ss` AS `ss`, `t6`.`tid` AS `tid`, SUM(`t6`.`w` * `t8`.`sv`) AS `es`
                  FROM `term_w` AS `t6`
                  JOIN (
                    SELECT `t7`.`s` AS `ss`, `t7`.`k` AS `sk`, `t7`.`v` AS `sv`
                    FROM __WALK0 AS `t7`
                    WHERE `t7`.`done` = 0L AND `t7`.`it` < 40L
                  ) AS `t8` ON `t6`.`j` = `t8`.`sk`
                  GROUP BY `t8`.`ss`, `t6`.`tid`
                ) AS `t9`
                JOIN (
                  SELECT `t10`.`tid` AS `tt`, `t10`.`eq_id` AS `eq_id`, `t10`.`c0` AS `c0`, `t10`.`c1` AS `c1`
                  FROM `terms` AS `t10`
                ) AS `t11` ON `t9`.`tid` = `t11`.`tt`
                JOIN (
                  SELECT `t12`.`s` AS `qs`, `t12`.`eq_id` AS `qe`, `t12`.`q` AS `q`
                  FROM `scen_q` AS `t12`
                ) AS `t13` ON `t9`.`ss` = `t13`.`qs` AND `t11`.`eq_id` = `t13`.`qe`
                GROUP BY `t9`.`ss`, `t11`.`eq_id`
              ) AS `t14`
            ) AS `t15` ON `t5`.`s` = `t15`.`ts` AND `t3`.`eq_id` = `t15`.`teq`
          ) AS `t16`
          JOIN `h0` AS `t17` ON `t16`.`eq_id` = `t17`.`j`
          GROUP BY `t16`.`s`, `t17`.`i`
        ) AS `t18`
      ) AS `t19` ON `t2`.`s` = `t19`.`ps` AND `t2`.`k` = `t19`.`pk`
    ) AS `t20`)
  SELECT *
  FROM __WALK0 AS `t21`
) AS `t22`
WHERE (`t22`.`done` IS DISTINCT FROM 0L) OR `t22`.`it` = 40L