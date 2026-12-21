SELECT "t22"."s" AS "s", "t22"."k" AS "k", "t22"."it" AS "it", "t22"."done" AS "done", "t22"."v" AS "v"
FROM (
  WITH RECURSIVE "__WALK0" AS (SELECT "t0"."s" AS "s", "t0"."k" AS "k", "t0"."v" AS "v", "t0"."v" AS "vp", CAST(0.0 AS NUMBER(1,1)) AS "pp", 0 AS "it", 0 AS "done"
    FROM "SEED_X" AS "t0"
    UNION ALL
    SELECT "t20"."s" AS "s", "t20"."k" AS "k", CASE WHEN "t20"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t20"."it" > 0 AND "t20"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t20"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t20"."num" AS DOUBLE) / CAST("t20"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t20"."v" + "t20"."pv") + CASE WHEN "t20"."it" > 0 AND "t20"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t20"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t20"."num" AS DOUBLE) / CAST("t20"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t20"."vp" + "t20"."pp") END AS "v", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."vp" ELSE "t20"."v" END AS "vp", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."pp" ELSE "t20"."pv" END AS "pp", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."it" ELSE "t20"."it" + 1 END AS "it", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."done" WHEN "t20"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t20"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t20"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
    FROM (
      SELECT *, CASE WHEN "t2"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END AS "pv", MAX(abs(CASE WHEN "t2"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END)) OVER (PARTITION BY "t2"."s") AS "maxp", SUM(CASE WHEN "t2"."k" >= 1 THEN CASE WHEN "t2"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END * (CASE WHEN "t2"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END - "t2"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t2"."s") AS "num", SUM(CASE WHEN "t2"."k" >= 1 THEN (CASE WHEN "t2"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END - "t2"."pp") * (CASE WHEN "t2"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END - "t2"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t2"."s") AS "den"
      FROM (
        SELECT *
        FROM "__WALK0" AS "t1"
        WHERE "t1"."done" = 0 AND "t1"."it" < 40
      ) AS "t2"
      LEFT OUTER JOIN (
        SELECT "t16"."s" AS "ps", "t17"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t17"."h" * "t16"."f") AS "p"
        FROM (
          SELECT "t5"."s" AS "s", "t3"."eq_id" AS "eq_id", "t3"."k0" + "t3"."k1" * "t5"."q" + "t15"."tv" AS "f"
          FROM "EQS" AS "t3"
          JOIN (
            SELECT "t4"."s" AS "s", "t4"."eq_id" AS "qeq", "t4"."q" AS "q"
            FROM "SCEN_Q" AS "t4"
          ) AS "t5" ON "t3"."eq_id" = "t5"."qeq"
          JOIN (
            SELECT "t9"."ss" AS "ts", "t11"."eq_id" AS "teq", SUM(("t11"."c0" + "t11"."c1" * "t13"."q") * exp("t9"."es")) AS "tv"
            FROM (
              SELECT "t8"."ss" AS "ss", "t6"."tid" AS "tid", SUM("t6"."w" * "t8"."sv") AS "es"
              FROM "TERM_W" AS "t6"
              JOIN (
                SELECT "t7"."s" AS "ss", "t7"."k" AS "sk", "t7"."v" AS "sv"
                FROM "__WALK0" AS "t7"
                WHERE "t7"."done" = 0 AND "t7"."it" < 40
              ) AS "t8" ON "t6"."j" = "t8"."sk"
              GROUP BY "t8"."ss", "t6"."tid"
            ) AS "t9"
            JOIN (
              SELECT "t10"."tid" AS "tt", "t10"."eq_id" AS "eq_id", "t10"."c0" AS "c0", "t10"."c1" AS "c1"
              FROM "TERMS" AS "t10"
            ) AS "t11" ON "t9"."tid" = "t11"."tt"
            JOIN (
              SELECT "t12"."s" AS "qs", "t12"."eq_id" AS "qe", "t12"."q" AS "q"
              FROM "SCEN_Q" AS "t12"
            ) AS "t13" ON "t9"."ss" = "t13"."qs" AND "t11"."eq_id" = "t13"."qe"
            GROUP BY "t9"."ss", "t11"."eq_id"
          ) AS "t15" ON "t5"."s" = "t15"."ts" AND "t3"."eq_id" = "t15"."teq"
        ) AS "t16"
        JOIN "H0" AS "t17" ON "t16"."eq_id" = "t17"."j"
        GROUP BY "t16"."s", "t17"."i"
      ) AS "t19" ON "t2"."s" = "t19"."ps" AND "t2"."k" = "t19"."pk"
    ) AS "t20")
  SELECT *
  FROM "__WALK0" AS "t21"
) AS "t22"
WHERE ("t22"."done" IS DISTINCT FROM 0) OR "t22"."it" = 40