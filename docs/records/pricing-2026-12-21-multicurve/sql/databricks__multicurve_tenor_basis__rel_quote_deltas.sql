WITH __let0 AS (SELECT *
  FROM (
    SELECT `t0`.`i` AS `i`
    FROM `gvec` AS `t0`
  ) AS `t1`
  JOIN (
    SELECT `t2`.`i` AS `j`
    FROM `gvec` AS `t2`
  ) AS `t3` ON TRUE), __let1 AS (SELECT `t9`.`k` AS `k`, `t9`.`v` AS `v`
  FROM `fitted_x` AS `t9`
  WHERE `t9`.`s` = 0L)
SELECT `t24`.`i` + 1L AS `k`, `t24`.`j` AS `q_idx`, 0.0E0 - `t24`.`h` * `t33`.`d` AS `dx_dq`
FROM (
  SELECT `t23`.`i` AS `i`, `t23`.`j` - 30L AS `j`, `t23`.`v` AS `h`
  FROM (
    WITH RECURSIVE __WALK0 AS (SELECT 0L AS `k`, `t19`.`i` AS `i`, `t19`.`j` AS `j`, `t19`.`v` AS `v`
      FROM (
        SELECT `t4`.`i` AS `i`, `t4`.`j` AS `j`, CASE WHEN `t17`.`jv` IS NULL THEN 0.0E0 ELSE `t17`.`jv` END AS `v`
        FROM __let0 AS `t4`
        LEFT OUTER JOIN (
          SELECT `t16`.`i` AS `ji`, `t16`.`j` AS `jj`, `t16`.`v` AS `jv`
          FROM (
            SELECT `t13`.`i` AS `i`, `t15`.`j` AS `j`, SUM(`t13`.`e` * `t15`.`w`) AS `v`
            FROM (
              SELECT `t5`.`tid` AS `tid`, `t5`.`eq_id` AS `i`, (`t5`.`c0` + `t5`.`c1` * `t7`.`q`) * exp(`t12`.`es`) AS `e`
              FROM `terms` AS `t5`
              JOIN (
                SELECT `t6`.`eq_id` AS `qe`, `t6`.`q` AS `q`
                FROM `scen_q` AS `t6`
                WHERE `t6`.`s` = 0L
              ) AS `t7` ON `t5`.`eq_id` = `t7`.`qe`
              JOIN (
                SELECT `t11`.`tid` AS `et`, `t11`.`s` AS `es`
                FROM (
                  SELECT `t8`.`tid` AS `tid`, SUM(`t8`.`w` * `t10`.`v`) AS `s`
                  FROM `term_w` AS `t8`
                  JOIN __let1 AS `t10` ON `t8`.`j` = `t10`.`k`
                  GROUP BY `t8`.`tid`
                ) AS `t11`
              ) AS `t12` ON `t5`.`tid` = `t12`.`et`
            ) AS `t13`
            JOIN (
              SELECT `t14`.`tid` AS `wt`, `t14`.`j` - 1L AS `j`, `t14`.`w` AS `w`
              FROM `term_w` AS `t14`
              WHERE `t14`.`j` >= 1L
            ) AS `t15` ON `t13`.`tid` = `t15`.`wt`
            GROUP BY `t13`.`i`, `t15`.`j`
          ) AS `t16`
        ) AS `t17` ON `t4`.`i` = `t17`.`ji` AND `t4`.`j` = `t17`.`jj`
        UNION ALL
        SELECT `t18`.`i` AS `i`, `t18`.`j` + 30L AS `j`, CASE WHEN `t18`.`i` = `t18`.`j` THEN 1.0E0 ELSE 0.0E0 END AS `v`
        FROM __let0 AS `t18`
      ) AS `t19`
      UNION ALL
      SELECT `t21`.`k` + 1L AS `k`, `t21`.`i` AS `i`, `t21`.`j` AS `j`, CASE WHEN `t21`.`i` = `t21`.`k` THEN CASE WHEN CASE WHEN abs(`t21`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t21`.`pkk` END = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t21`.`pkj` AS DOUBLE) / CAST(CASE WHEN abs(`t21`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t21`.`pkk` END AS DOUBLE)) END ELSE `t21`.`v` - CASE WHEN CASE WHEN abs(`t21`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t21`.`pkk` END = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (CAST(`t21`.`pik` AS DOUBLE) / CAST(CASE WHEN abs(`t21`.`pkk`) < 1.0E-14 THEN CASE WHEN 0.0E0 = 0L THEN CAST(raise_error(chr(31) || ('LG#1') || chr(31)) AS DOUBLE) ELSE (0.0E0 / 0.0E0) END ELSE `t21`.`pkk` END AS DOUBLE)) END * `t21`.`pkj` END AS `v`
      FROM (
        SELECT `t20`.`k` AS `k`, `t20`.`i` AS `i`, `t20`.`j` AS `j`, `t20`.`v` AS `v`, SUM(CASE WHEN `t20`.`j` = `t20`.`k` THEN `t20`.`v` ELSE 0.0E0 END) OVER (PARTITION BY `t20`.`k`, `t20`.`i`) AS `pik`, SUM(CASE WHEN `t20`.`i` = `t20`.`k` THEN `t20`.`v` ELSE 0.0E0 END) OVER (PARTITION BY `t20`.`k`, `t20`.`j`) AS `pkj`, SUM(CASE WHEN `t20`.`i` = `t20`.`k` AND `t20`.`j` = `t20`.`k` THEN `t20`.`v` ELSE 0.0E0 END) OVER (PARTITION BY `t20`.`k`) AS `pkk`
        FROM __WALK0 AS `t20`
        WHERE `t20`.`k` < 30L
      ) AS `t21`)
    SELECT *
    FROM __WALK0 AS `t22`
  ) AS `t23`
  WHERE `t23`.`k` = 30L AND `t23`.`j` >= 30L
) AS `t24`
JOIN (
  SELECT `t25`.`eq_id` AS `dj`, `t25`.`k1` + CASE WHEN `t32`.`ds` IS NULL THEN 0.0E0 ELSE `t32`.`ds` END AS `d`
  FROM `eqs` AS `t25`
  LEFT OUTER JOIN (
    SELECT `t31`.`eq_id` AS `deq`, `t31`.`ds` AS `ds`
    FROM (
      SELECT `t26`.`eq_id` AS `eq_id`, SUM(`t26`.`c1` * exp(`t30`.`es`)) AS `ds`
      FROM `terms` AS `t26`
      JOIN (
        SELECT `t29`.`tid` AS `et`, `t29`.`s` AS `es`
        FROM (
          SELECT `t27`.`tid` AS `tid`, SUM(`t27`.`w` * `t28`.`v`) AS `s`
          FROM `term_w` AS `t27`
          JOIN __let1 AS `t28` ON `t27`.`j` = `t28`.`k`
          GROUP BY `t27`.`tid`
        ) AS `t29`
      ) AS `t30` ON `t26`.`tid` = `t30`.`et`
      GROUP BY `t26`.`eq_id`
    ) AS `t31`
  ) AS `t32` ON `t25`.`eq_id` = `t32`.`deq`
) AS `t33` ON `t24`.`j` = `t33`.`dj`