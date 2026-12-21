WITH __let0 AS (SELECT *
  FROM (
    SELECT `t17`.`i` AS `i`
    FROM `gvec` AS `t17`
  ) AS `t18`
  JOIN (
    SELECT `t19`.`i` AS `j`
    FROM `gvec` AS `t19`
  ) AS `t20` ON TRUE)
SELECT `t46`.`s` AS `s`, `t46`.`k` AS `k`, `t46`.`it` AS `it`, `t46`.`done` AS `done`, `t46`.`v` AS `v`
FROM (
  WITH RECURSIVE __WALK0 AS (SELECT `t0`.`s` AS `s`, `t0`.`k` AS `k`, `t0`.`v` AS `v`, `t0`.`v` AS `vp`, 0.0E0 AS `pp`, 0L AS `it`, 0L AS `done`
    FROM `seed_x` AS `t0`
    UNION ALL
    SELECT `t44`.`s` AS `s`, `t44`.`k` AS `k`, CASE WHEN `t44`.`k` = 0L THEN 0.0E0 WHEN (`t44`.`done` IS DISTINCT FROM 0L) THEN `t44`.`v` ELSE (1.0E0 - CASE WHEN `t44`.`it` > 0L AND `t44`.`den` > 1.0E-30 THEN greatest(-5.0E0, least(5.0E0, CASE WHEN `t44`.`den` = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t44`.`num` AS DOUBLE) / CAST(`t44`.`den` AS DOUBLE)) END)) ELSE 0.0E0 END) * (`t44`.`v` + `t44`.`pv`) + CASE WHEN `t44`.`it` > 0L AND `t44`.`den` > 1.0E-30 THEN greatest(-5.0E0, least(5.0E0, CASE WHEN `t44`.`den` = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t44`.`num` AS DOUBLE) / CAST(`t44`.`den` AS DOUBLE)) END)) ELSE 0.0E0 END * (`t44`.`vp` + `t44`.`pp`) END AS `v`, CASE WHEN (`t44`.`done` IS DISTINCT FROM 0L) THEN `t44`.`vp` ELSE `t44`.`v` END AS `vp`, CASE WHEN (`t44`.`done` IS DISTINCT FROM 0L) THEN `t44`.`pp` ELSE `t44`.`pv` END AS `pp`, CASE WHEN (`t44`.`done` IS DISTINCT FROM 0L) THEN `t44`.`it` ELSE `t44`.`it` + 1L END AS `it`, CASE WHEN (`t44`.`done` IS DISTINCT FROM 0L) THEN `t44`.`done` WHEN `t44`.`maxp` >= 0.0E0 AND `t44`.`maxp` <= 1.0E-13 THEN 1L WHEN NOT `t44`.`maxp` >= 0.0E0 THEN -1L ELSE 0L END AS `done`
    FROM (
      SELECT *, CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t43`.`p` END AS `pv`, MAX(abs(CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t43`.`p` END)) OVER (PARTITION BY `t2`.`s`) AS `maxp`, SUM(CASE WHEN `t2`.`k` >= 1L THEN CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t43`.`p` END * (CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t43`.`p` END - `t2`.`pp`) ELSE 0.0E0 END) OVER (PARTITION BY `t2`.`s`) AS `num`, SUM(CASE WHEN `t2`.`k` >= 1L THEN (CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t43`.`p` END - `t2`.`pp`) * (CASE WHEN `t2`.`k` = 0L THEN 0.0E0 ELSE `t43`.`p` END - `t2`.`pp`) ELSE 0.0E0 END) OVER (PARTITION BY `t2`.`s`) AS `den`
      FROM (
        SELECT *
        FROM __WALK0 AS `t1`
        WHERE `t1`.`done` = 0L AND `t1`.`it` < 40L
      ) AS `t2`
      LEFT OUTER JOIN (
        SELECT `t42`.`s` AS `ps`, `t42`.`i` + 1L AS `pk`, `t42`.`p` AS `p`
        FROM (
          SELECT `t16`.`s` AS `s`, `t41`.`i` AS `i`, SUM(0.0E0 - `t41`.`h` * `t16`.`f`) AS `p`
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
          JOIN (
            SELECT `t40`.`i` AS `i`, `t40`.`j` - 17L AS `j`, `t40`.`v` AS `h`
            FROM (
              WITH RECURSIVE __WALK1 AS (SELECT 0L AS `k`, `t36`.`i` AS `i`, `t36`.`j` AS `j`, `t36`.`v` AS `v`
                FROM (
                  SELECT `t21`.`i` AS `i`, `t21`.`j` AS `j`, CASE WHEN `t34`.`jv` IS NULL THEN 0.0E0 ELSE `t34`.`jv` END AS `v`
                  FROM __let0 AS `t21`
                  LEFT OUTER JOIN (
                    SELECT `t33`.`i` AS `ji`, `t33`.`j` AS `jj`, `t33`.`v` AS `jv`
                    FROM (
                      SELECT `t30`.`i` AS `i`, `t32`.`j` AS `j`, SUM(`t30`.`e` * `t32`.`w`) AS `v`
                      FROM (
                        SELECT `t22`.`tid` AS `tid`, `t22`.`eq_id` AS `i`, (`t22`.`c0` + `t22`.`c1` * `t24`.`q`) * exp(`t29`.`es`) AS `e`
                        FROM `terms` AS `t22`
                        JOIN (
                          SELECT `t23`.`eq_id` AS `qe`, `t23`.`q` AS `q`
                          FROM `scen_q` AS `t23`
                          WHERE `t23`.`s` = 0L
                        ) AS `t24` ON `t22`.`eq_id` = `t24`.`qe`
                        JOIN (
                          SELECT `t28`.`tid` AS `et`, `t28`.`s` AS `es`
                          FROM (
                            SELECT `t25`.`tid` AS `tid`, SUM(`t25`.`w` * `t27`.`v`) AS `s`
                            FROM `term_w` AS `t25`
                            JOIN (
                              SELECT `t26`.`k` AS `k`, `t26`.`v` AS `v`
                              FROM `seed_x` AS `t26`
                              WHERE `t26`.`s` = 0L
                            ) AS `t27` ON `t25`.`j` = `t27`.`k`
                            GROUP BY `t25`.`tid`
                          ) AS `t28`
                        ) AS `t29` ON `t22`.`tid` = `t29`.`et`
                      ) AS `t30`
                      JOIN (
                        SELECT `t31`.`tid` AS `wt`, `t31`.`j` - 1L AS `j`, `t31`.`w` AS `w`
                        FROM `term_w` AS `t31`
                        WHERE `t31`.`j` >= 1L
                      ) AS `t32` ON `t30`.`tid` = `t32`.`wt`
                      GROUP BY `t30`.`i`, `t32`.`j`
                    ) AS `t33`
                  ) AS `t34` ON `t21`.`i` = `t34`.`ji` AND `t21`.`j` = `t34`.`jj`
                  UNION ALL
                  SELECT `t35`.`i` AS `i`, `t35`.`j` + 17L AS `j`, CASE WHEN `t35`.`i` = `t35`.`j` THEN 1.0E0 ELSE 0.0E0 END AS `v`
                  FROM __let0 AS `t35`
                ) AS `t36`
                UNION ALL
                SELECT `t38`.`k` + 1L AS `k`, `t38`.`i` AS `i`, `t38`.`j` AS `j`, CASE WHEN `t38`.`i` = `t38`.`k` THEN CASE WHEN CASE WHEN abs(`t38`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t38`.`pkk` END = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t38`.`pkj` AS DOUBLE) / CAST(CASE WHEN abs(`t38`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t38`.`pkk` END AS DOUBLE)) END ELSE `t38`.`v` - CASE WHEN CASE WHEN abs(`t38`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t38`.`pkk` END = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t38`.`pik` AS DOUBLE) / CAST(CASE WHEN abs(`t38`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t38`.`pkk` END AS DOUBLE)) END * `t38`.`pkj` END AS `v`
                FROM (
                  SELECT `t37`.`k` AS `k`, `t37`.`i` AS `i`, `t37`.`j` AS `j`, `t37`.`v` AS `v`, SUM(CASE WHEN `t37`.`j` = `t37`.`k` THEN `t37`.`v` ELSE 0.0E0 END) OVER (PARTITION BY `t37`.`k`, `t37`.`i`) AS `pik`, SUM(CASE WHEN `t37`.`i` = `t37`.`k` THEN `t37`.`v` ELSE 0.0E0 END) OVER (PARTITION BY `t37`.`k`, `t37`.`j`) AS `pkj`, SUM(CASE WHEN `t37`.`i` = `t37`.`k` AND `t37`.`j` = `t37`.`k` THEN `t37`.`v` ELSE 0.0E0 END) OVER (PARTITION BY `t37`.`k`) AS `pkk`
                  FROM __WALK1 AS `t37`
                  WHERE `t37`.`k` < 17L
                ) AS `t38`)
              SELECT *
              FROM __WALK1 AS `t39`
            ) AS `t40`
            WHERE `t40`.`k` = 17L AND `t40`.`j` >= 17L
          ) AS `t41` ON `t16`.`eq_id` = `t41`.`j`
          GROUP BY `t16`.`s`, `t41`.`i`
        ) AS `t42`
      ) AS `t43` ON `t2`.`s` = `t43`.`ps` AND `t2`.`k` = `t43`.`pk`
    ) AS `t44`)
  SELECT *
  FROM __WALK0 AS `t45`
) AS `t46`
WHERE (`t46`.`done` IS DISTINCT FROM 0L) OR `t46`.`it` = 40L