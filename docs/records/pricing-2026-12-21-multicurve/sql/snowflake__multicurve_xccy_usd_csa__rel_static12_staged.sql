WITH "__let0" AS (SELECT "t0"."s" AS "s", "t0"."k" AS "k", "t0"."v" AS "v", "t0"."v" AS "vp", CAST(0.0 AS NUMBER(1,1)) AS "pp", 0 AS "it", 0 AS "done"
  FROM "SEED_X" AS "t0"), "__let1" AS (SELECT *
  FROM "EQS" AS "t2"
  JOIN (
    SELECT "t3"."s" AS "s", "t3"."eq_id" AS "qeq", "t3"."q" AS "q"
    FROM "SCEN_Q" AS "t3"
  ) AS "t4" ON "t2"."eq_id" = "t4"."qeq"), "__let2" AS (SELECT "t10"."tid" AS "tt", "t10"."eq_id" AS "eq_id", "t10"."c0" AS "c0", "t10"."c1" AS "c1"
  FROM "TERMS" AS "t10"), "__let3" AS (SELECT "t12"."s" AS "qs", "t12"."eq_id" AS "qe", "t12"."q" AS "q"
  FROM "SCEN_Q" AS "t12"), "__let4" AS (SELECT "t20"."s" AS "s", "t20"."k" AS "k", CASE WHEN "t20"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t20"."it" > 0 AND "t20"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t20"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t20"."num" AS DOUBLE) / CAST("t20"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t20"."v" + "t20"."pv") + CASE WHEN "t20"."it" > 0 AND "t20"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t20"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t20"."num" AS DOUBLE) / CAST("t20"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t20"."vp" + "t20"."pp") END AS "v", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."vp" ELSE "t20"."v" END AS "vp", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."pp" ELSE "t20"."pv" END AS "pp", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."it" ELSE "t20"."it" + 1 END AS "it", CASE WHEN ("t20"."done" IS DISTINCT FROM 0) THEN "t20"."done" WHEN "t20"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t20"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t20"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t1"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END AS "pv", MAX(abs(CASE WHEN "t1"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END)) OVER (PARTITION BY "t1"."s") AS "maxp", SUM(CASE WHEN "t1"."k" >= 1 THEN CASE WHEN "t1"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END * (CASE WHEN "t1"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END - "t1"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t1"."s") AS "num", SUM(CASE WHEN "t1"."k" >= 1 THEN (CASE WHEN "t1"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END - "t1"."pp") * (CASE WHEN "t1"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t19"."p" END - "t1"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t1"."s") AS "den"
    FROM "__let0" AS "t1"
    LEFT OUTER JOIN (
      SELECT "t16"."s" AS "ps", "t17"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t17"."h" * "t16"."f") AS "p"
      FROM (
        SELECT "t5"."s" AS "s", "t5"."eq_id" AS "eq_id", "t5"."k0" + "t5"."k1" * "t5"."q" + "t15"."tv" AS "f"
        FROM "__let1" AS "t5"
        JOIN (
          SELECT "t9"."ss" AS "ts", "t11"."eq_id" AS "teq", SUM(("t11"."c0" + "t11"."c1" * "t13"."q") * exp("t9"."es")) AS "tv"
          FROM (
            SELECT "t8"."ss" AS "ss", "t6"."tid" AS "tid", SUM("t6"."w" * "t8"."sv") AS "es"
            FROM "TERM_W" AS "t6"
            JOIN (
              SELECT "t7"."s" AS "ss", "t7"."k" AS "sk", "t7"."v" AS "sv"
              FROM "__let0" AS "t7"
            ) AS "t8" ON "t6"."j" = "t8"."sk"
            GROUP BY "t8"."ss", "t6"."tid"
          ) AS "t9"
          JOIN "__let2" AS "t11" ON "t9"."tid" = "t11"."tt"
          JOIN "__let3" AS "t13" ON "t9"."ss" = "t13"."qs" AND "t11"."eq_id" = "t13"."qe"
          GROUP BY "t9"."ss", "t11"."eq_id"
        ) AS "t15" ON "t5"."s" = "t15"."ts" AND "t5"."eq_id" = "t15"."teq"
      ) AS "t16"
      JOIN "H0" AS "t17" ON "t16"."eq_id" = "t17"."j"
      GROUP BY "t16"."s", "t17"."i"
    ) AS "t19" ON "t1"."s" = "t19"."ps" AND "t1"."k" = "t19"."pk"
  ) AS "t20"), "__let5" AS (SELECT "t35"."s" AS "s", "t35"."k" AS "k", CASE WHEN "t35"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t35"."done" IS DISTINCT FROM 0) THEN "t35"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t35"."it" > 0 AND "t35"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t35"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t35"."num" AS DOUBLE) / CAST("t35"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t35"."v" + "t35"."pv") + CASE WHEN "t35"."it" > 0 AND "t35"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t35"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t35"."num" AS DOUBLE) / CAST("t35"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t35"."vp" + "t35"."pp") END AS "v", CASE WHEN ("t35"."done" IS DISTINCT FROM 0) THEN "t35"."vp" ELSE "t35"."v" END AS "vp", CASE WHEN ("t35"."done" IS DISTINCT FROM 0) THEN "t35"."pp" ELSE "t35"."pv" END AS "pp", CASE WHEN ("t35"."done" IS DISTINCT FROM 0) THEN "t35"."it" ELSE "t35"."it" + 1 END AS "it", CASE WHEN ("t35"."done" IS DISTINCT FROM 0) THEN "t35"."done" WHEN "t35"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t35"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t35"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t21"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t34"."p" END AS "pv", MAX(abs(CASE WHEN "t21"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t34"."p" END)) OVER (PARTITION BY "t21"."s") AS "maxp", SUM(CASE WHEN "t21"."k" >= 1 THEN CASE WHEN "t21"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t34"."p" END * (CASE WHEN "t21"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t34"."p" END - "t21"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t21"."s") AS "num", SUM(CASE WHEN "t21"."k" >= 1 THEN (CASE WHEN "t21"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t34"."p" END - "t21"."pp") * (CASE WHEN "t21"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t34"."p" END - "t21"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t21"."s") AS "den"
    FROM "__let4" AS "t21"
    LEFT OUTER JOIN (
      SELECT "t31"."s" AS "ps", "t32"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t32"."h" * "t31"."f") AS "p"
      FROM (
        SELECT "t22"."s" AS "s", "t22"."eq_id" AS "eq_id", "t22"."k0" + "t22"."k1" * "t22"."q" + "t30"."tv" AS "f"
        FROM "__let1" AS "t22"
        JOIN (
          SELECT "t26"."ss" AS "ts", "t27"."eq_id" AS "teq", SUM(("t27"."c0" + "t27"."c1" * "t28"."q") * exp("t26"."es")) AS "tv"
          FROM (
            SELECT "t25"."ss" AS "ss", "t23"."tid" AS "tid", SUM("t23"."w" * "t25"."sv") AS "es"
            FROM "TERM_W" AS "t23"
            JOIN (
              SELECT "t24"."s" AS "ss", "t24"."k" AS "sk", "t24"."v" AS "sv"
              FROM "__let4" AS "t24"
            ) AS "t25" ON "t23"."j" = "t25"."sk"
            GROUP BY "t25"."ss", "t23"."tid"
          ) AS "t26"
          JOIN "__let2" AS "t27" ON "t26"."tid" = "t27"."tt"
          JOIN "__let3" AS "t28" ON "t26"."ss" = "t28"."qs" AND "t27"."eq_id" = "t28"."qe"
          GROUP BY "t26"."ss", "t27"."eq_id"
        ) AS "t30" ON "t22"."s" = "t30"."ts" AND "t22"."eq_id" = "t30"."teq"
      ) AS "t31"
      JOIN "H0" AS "t32" ON "t31"."eq_id" = "t32"."j"
      GROUP BY "t31"."s", "t32"."i"
    ) AS "t34" ON "t21"."s" = "t34"."ps" AND "t21"."k" = "t34"."pk"
  ) AS "t35"), "__let6" AS (SELECT "t50"."s" AS "s", "t50"."k" AS "k", CASE WHEN "t50"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t50"."done" IS DISTINCT FROM 0) THEN "t50"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t50"."it" > 0 AND "t50"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t50"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t50"."num" AS DOUBLE) / CAST("t50"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t50"."v" + "t50"."pv") + CASE WHEN "t50"."it" > 0 AND "t50"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t50"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t50"."num" AS DOUBLE) / CAST("t50"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t50"."vp" + "t50"."pp") END AS "v", CASE WHEN ("t50"."done" IS DISTINCT FROM 0) THEN "t50"."vp" ELSE "t50"."v" END AS "vp", CASE WHEN ("t50"."done" IS DISTINCT FROM 0) THEN "t50"."pp" ELSE "t50"."pv" END AS "pp", CASE WHEN ("t50"."done" IS DISTINCT FROM 0) THEN "t50"."it" ELSE "t50"."it" + 1 END AS "it", CASE WHEN ("t50"."done" IS DISTINCT FROM 0) THEN "t50"."done" WHEN "t50"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t50"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t50"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t36"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t49"."p" END AS "pv", MAX(abs(CASE WHEN "t36"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t49"."p" END)) OVER (PARTITION BY "t36"."s") AS "maxp", SUM(CASE WHEN "t36"."k" >= 1 THEN CASE WHEN "t36"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t49"."p" END * (CASE WHEN "t36"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t49"."p" END - "t36"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t36"."s") AS "num", SUM(CASE WHEN "t36"."k" >= 1 THEN (CASE WHEN "t36"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t49"."p" END - "t36"."pp") * (CASE WHEN "t36"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t49"."p" END - "t36"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t36"."s") AS "den"
    FROM "__let5" AS "t36"
    LEFT OUTER JOIN (
      SELECT "t46"."s" AS "ps", "t47"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t47"."h" * "t46"."f") AS "p"
      FROM (
        SELECT "t37"."s" AS "s", "t37"."eq_id" AS "eq_id", "t37"."k0" + "t37"."k1" * "t37"."q" + "t45"."tv" AS "f"
        FROM "__let1" AS "t37"
        JOIN (
          SELECT "t41"."ss" AS "ts", "t42"."eq_id" AS "teq", SUM(("t42"."c0" + "t42"."c1" * "t43"."q") * exp("t41"."es")) AS "tv"
          FROM (
            SELECT "t40"."ss" AS "ss", "t38"."tid" AS "tid", SUM("t38"."w" * "t40"."sv") AS "es"
            FROM "TERM_W" AS "t38"
            JOIN (
              SELECT "t39"."s" AS "ss", "t39"."k" AS "sk", "t39"."v" AS "sv"
              FROM "__let5" AS "t39"
            ) AS "t40" ON "t38"."j" = "t40"."sk"
            GROUP BY "t40"."ss", "t38"."tid"
          ) AS "t41"
          JOIN "__let2" AS "t42" ON "t41"."tid" = "t42"."tt"
          JOIN "__let3" AS "t43" ON "t41"."ss" = "t43"."qs" AND "t42"."eq_id" = "t43"."qe"
          GROUP BY "t41"."ss", "t42"."eq_id"
        ) AS "t45" ON "t37"."s" = "t45"."ts" AND "t37"."eq_id" = "t45"."teq"
      ) AS "t46"
      JOIN "H0" AS "t47" ON "t46"."eq_id" = "t47"."j"
      GROUP BY "t46"."s", "t47"."i"
    ) AS "t49" ON "t36"."s" = "t49"."ps" AND "t36"."k" = "t49"."pk"
  ) AS "t50"), "__let7" AS (SELECT "t65"."s" AS "s", "t65"."k" AS "k", CASE WHEN "t65"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t65"."done" IS DISTINCT FROM 0) THEN "t65"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t65"."it" > 0 AND "t65"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t65"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t65"."num" AS DOUBLE) / CAST("t65"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t65"."v" + "t65"."pv") + CASE WHEN "t65"."it" > 0 AND "t65"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t65"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t65"."num" AS DOUBLE) / CAST("t65"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t65"."vp" + "t65"."pp") END AS "v", CASE WHEN ("t65"."done" IS DISTINCT FROM 0) THEN "t65"."vp" ELSE "t65"."v" END AS "vp", CASE WHEN ("t65"."done" IS DISTINCT FROM 0) THEN "t65"."pp" ELSE "t65"."pv" END AS "pp", CASE WHEN ("t65"."done" IS DISTINCT FROM 0) THEN "t65"."it" ELSE "t65"."it" + 1 END AS "it", CASE WHEN ("t65"."done" IS DISTINCT FROM 0) THEN "t65"."done" WHEN "t65"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t65"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t65"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t51"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t64"."p" END AS "pv", MAX(abs(CASE WHEN "t51"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t64"."p" END)) OVER (PARTITION BY "t51"."s") AS "maxp", SUM(CASE WHEN "t51"."k" >= 1 THEN CASE WHEN "t51"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t64"."p" END * (CASE WHEN "t51"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t64"."p" END - "t51"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t51"."s") AS "num", SUM(CASE WHEN "t51"."k" >= 1 THEN (CASE WHEN "t51"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t64"."p" END - "t51"."pp") * (CASE WHEN "t51"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t64"."p" END - "t51"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t51"."s") AS "den"
    FROM "__let6" AS "t51"
    LEFT OUTER JOIN (
      SELECT "t61"."s" AS "ps", "t62"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t62"."h" * "t61"."f") AS "p"
      FROM (
        SELECT "t52"."s" AS "s", "t52"."eq_id" AS "eq_id", "t52"."k0" + "t52"."k1" * "t52"."q" + "t60"."tv" AS "f"
        FROM "__let1" AS "t52"
        JOIN (
          SELECT "t56"."ss" AS "ts", "t57"."eq_id" AS "teq", SUM(("t57"."c0" + "t57"."c1" * "t58"."q") * exp("t56"."es")) AS "tv"
          FROM (
            SELECT "t55"."ss" AS "ss", "t53"."tid" AS "tid", SUM("t53"."w" * "t55"."sv") AS "es"
            FROM "TERM_W" AS "t53"
            JOIN (
              SELECT "t54"."s" AS "ss", "t54"."k" AS "sk", "t54"."v" AS "sv"
              FROM "__let6" AS "t54"
            ) AS "t55" ON "t53"."j" = "t55"."sk"
            GROUP BY "t55"."ss", "t53"."tid"
          ) AS "t56"
          JOIN "__let2" AS "t57" ON "t56"."tid" = "t57"."tt"
          JOIN "__let3" AS "t58" ON "t56"."ss" = "t58"."qs" AND "t57"."eq_id" = "t58"."qe"
          GROUP BY "t56"."ss", "t57"."eq_id"
        ) AS "t60" ON "t52"."s" = "t60"."ts" AND "t52"."eq_id" = "t60"."teq"
      ) AS "t61"
      JOIN "H0" AS "t62" ON "t61"."eq_id" = "t62"."j"
      GROUP BY "t61"."s", "t62"."i"
    ) AS "t64" ON "t51"."s" = "t64"."ps" AND "t51"."k" = "t64"."pk"
  ) AS "t65"), "__let8" AS (SELECT "t80"."s" AS "s", "t80"."k" AS "k", CASE WHEN "t80"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t80"."done" IS DISTINCT FROM 0) THEN "t80"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t80"."it" > 0 AND "t80"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t80"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t80"."num" AS DOUBLE) / CAST("t80"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t80"."v" + "t80"."pv") + CASE WHEN "t80"."it" > 0 AND "t80"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t80"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t80"."num" AS DOUBLE) / CAST("t80"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t80"."vp" + "t80"."pp") END AS "v", CASE WHEN ("t80"."done" IS DISTINCT FROM 0) THEN "t80"."vp" ELSE "t80"."v" END AS "vp", CASE WHEN ("t80"."done" IS DISTINCT FROM 0) THEN "t80"."pp" ELSE "t80"."pv" END AS "pp", CASE WHEN ("t80"."done" IS DISTINCT FROM 0) THEN "t80"."it" ELSE "t80"."it" + 1 END AS "it", CASE WHEN ("t80"."done" IS DISTINCT FROM 0) THEN "t80"."done" WHEN "t80"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t80"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t80"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t66"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t79"."p" END AS "pv", MAX(abs(CASE WHEN "t66"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t79"."p" END)) OVER (PARTITION BY "t66"."s") AS "maxp", SUM(CASE WHEN "t66"."k" >= 1 THEN CASE WHEN "t66"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t79"."p" END * (CASE WHEN "t66"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t79"."p" END - "t66"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t66"."s") AS "num", SUM(CASE WHEN "t66"."k" >= 1 THEN (CASE WHEN "t66"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t79"."p" END - "t66"."pp") * (CASE WHEN "t66"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t79"."p" END - "t66"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t66"."s") AS "den"
    FROM "__let7" AS "t66"
    LEFT OUTER JOIN (
      SELECT "t76"."s" AS "ps", "t77"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t77"."h" * "t76"."f") AS "p"
      FROM (
        SELECT "t67"."s" AS "s", "t67"."eq_id" AS "eq_id", "t67"."k0" + "t67"."k1" * "t67"."q" + "t75"."tv" AS "f"
        FROM "__let1" AS "t67"
        JOIN (
          SELECT "t71"."ss" AS "ts", "t72"."eq_id" AS "teq", SUM(("t72"."c0" + "t72"."c1" * "t73"."q") * exp("t71"."es")) AS "tv"
          FROM (
            SELECT "t70"."ss" AS "ss", "t68"."tid" AS "tid", SUM("t68"."w" * "t70"."sv") AS "es"
            FROM "TERM_W" AS "t68"
            JOIN (
              SELECT "t69"."s" AS "ss", "t69"."k" AS "sk", "t69"."v" AS "sv"
              FROM "__let7" AS "t69"
            ) AS "t70" ON "t68"."j" = "t70"."sk"
            GROUP BY "t70"."ss", "t68"."tid"
          ) AS "t71"
          JOIN "__let2" AS "t72" ON "t71"."tid" = "t72"."tt"
          JOIN "__let3" AS "t73" ON "t71"."ss" = "t73"."qs" AND "t72"."eq_id" = "t73"."qe"
          GROUP BY "t71"."ss", "t72"."eq_id"
        ) AS "t75" ON "t67"."s" = "t75"."ts" AND "t67"."eq_id" = "t75"."teq"
      ) AS "t76"
      JOIN "H0" AS "t77" ON "t76"."eq_id" = "t77"."j"
      GROUP BY "t76"."s", "t77"."i"
    ) AS "t79" ON "t66"."s" = "t79"."ps" AND "t66"."k" = "t79"."pk"
  ) AS "t80"), "__let9" AS (SELECT "t95"."s" AS "s", "t95"."k" AS "k", CASE WHEN "t95"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t95"."done" IS DISTINCT FROM 0) THEN "t95"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t95"."it" > 0 AND "t95"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t95"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t95"."num" AS DOUBLE) / CAST("t95"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t95"."v" + "t95"."pv") + CASE WHEN "t95"."it" > 0 AND "t95"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t95"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t95"."num" AS DOUBLE) / CAST("t95"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t95"."vp" + "t95"."pp") END AS "v", CASE WHEN ("t95"."done" IS DISTINCT FROM 0) THEN "t95"."vp" ELSE "t95"."v" END AS "vp", CASE WHEN ("t95"."done" IS DISTINCT FROM 0) THEN "t95"."pp" ELSE "t95"."pv" END AS "pp", CASE WHEN ("t95"."done" IS DISTINCT FROM 0) THEN "t95"."it" ELSE "t95"."it" + 1 END AS "it", CASE WHEN ("t95"."done" IS DISTINCT FROM 0) THEN "t95"."done" WHEN "t95"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t95"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t95"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t81"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t94"."p" END AS "pv", MAX(abs(CASE WHEN "t81"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t94"."p" END)) OVER (PARTITION BY "t81"."s") AS "maxp", SUM(CASE WHEN "t81"."k" >= 1 THEN CASE WHEN "t81"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t94"."p" END * (CASE WHEN "t81"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t94"."p" END - "t81"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t81"."s") AS "num", SUM(CASE WHEN "t81"."k" >= 1 THEN (CASE WHEN "t81"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t94"."p" END - "t81"."pp") * (CASE WHEN "t81"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t94"."p" END - "t81"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t81"."s") AS "den"
    FROM "__let8" AS "t81"
    LEFT OUTER JOIN (
      SELECT "t91"."s" AS "ps", "t92"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t92"."h" * "t91"."f") AS "p"
      FROM (
        SELECT "t82"."s" AS "s", "t82"."eq_id" AS "eq_id", "t82"."k0" + "t82"."k1" * "t82"."q" + "t90"."tv" AS "f"
        FROM "__let1" AS "t82"
        JOIN (
          SELECT "t86"."ss" AS "ts", "t87"."eq_id" AS "teq", SUM(("t87"."c0" + "t87"."c1" * "t88"."q") * exp("t86"."es")) AS "tv"
          FROM (
            SELECT "t85"."ss" AS "ss", "t83"."tid" AS "tid", SUM("t83"."w" * "t85"."sv") AS "es"
            FROM "TERM_W" AS "t83"
            JOIN (
              SELECT "t84"."s" AS "ss", "t84"."k" AS "sk", "t84"."v" AS "sv"
              FROM "__let8" AS "t84"
            ) AS "t85" ON "t83"."j" = "t85"."sk"
            GROUP BY "t85"."ss", "t83"."tid"
          ) AS "t86"
          JOIN "__let2" AS "t87" ON "t86"."tid" = "t87"."tt"
          JOIN "__let3" AS "t88" ON "t86"."ss" = "t88"."qs" AND "t87"."eq_id" = "t88"."qe"
          GROUP BY "t86"."ss", "t87"."eq_id"
        ) AS "t90" ON "t82"."s" = "t90"."ts" AND "t82"."eq_id" = "t90"."teq"
      ) AS "t91"
      JOIN "H0" AS "t92" ON "t91"."eq_id" = "t92"."j"
      GROUP BY "t91"."s", "t92"."i"
    ) AS "t94" ON "t81"."s" = "t94"."ps" AND "t81"."k" = "t94"."pk"
  ) AS "t95"), "__let10" AS (SELECT "t110"."s" AS "s", "t110"."k" AS "k", CASE WHEN "t110"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t110"."done" IS DISTINCT FROM 0) THEN "t110"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t110"."it" > 0 AND "t110"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t110"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t110"."num" AS DOUBLE) / CAST("t110"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t110"."v" + "t110"."pv") + CASE WHEN "t110"."it" > 0 AND "t110"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t110"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t110"."num" AS DOUBLE) / CAST("t110"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t110"."vp" + "t110"."pp") END AS "v", CASE WHEN ("t110"."done" IS DISTINCT FROM 0) THEN "t110"."vp" ELSE "t110"."v" END AS "vp", CASE WHEN ("t110"."done" IS DISTINCT FROM 0) THEN "t110"."pp" ELSE "t110"."pv" END AS "pp", CASE WHEN ("t110"."done" IS DISTINCT FROM 0) THEN "t110"."it" ELSE "t110"."it" + 1 END AS "it", CASE WHEN ("t110"."done" IS DISTINCT FROM 0) THEN "t110"."done" WHEN "t110"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t110"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t110"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t96"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t109"."p" END AS "pv", MAX(abs(CASE WHEN "t96"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t109"."p" END)) OVER (PARTITION BY "t96"."s") AS "maxp", SUM(CASE WHEN "t96"."k" >= 1 THEN CASE WHEN "t96"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t109"."p" END * (CASE WHEN "t96"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t109"."p" END - "t96"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t96"."s") AS "num", SUM(CASE WHEN "t96"."k" >= 1 THEN (CASE WHEN "t96"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t109"."p" END - "t96"."pp") * (CASE WHEN "t96"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t109"."p" END - "t96"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t96"."s") AS "den"
    FROM "__let9" AS "t96"
    LEFT OUTER JOIN (
      SELECT "t106"."s" AS "ps", "t107"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t107"."h" * "t106"."f") AS "p"
      FROM (
        SELECT "t97"."s" AS "s", "t97"."eq_id" AS "eq_id", "t97"."k0" + "t97"."k1" * "t97"."q" + "t105"."tv" AS "f"
        FROM "__let1" AS "t97"
        JOIN (
          SELECT "t101"."ss" AS "ts", "t102"."eq_id" AS "teq", SUM(("t102"."c0" + "t102"."c1" * "t103"."q") * exp("t101"."es")) AS "tv"
          FROM (
            SELECT "t100"."ss" AS "ss", "t98"."tid" AS "tid", SUM("t98"."w" * "t100"."sv") AS "es"
            FROM "TERM_W" AS "t98"
            JOIN (
              SELECT "t99"."s" AS "ss", "t99"."k" AS "sk", "t99"."v" AS "sv"
              FROM "__let9" AS "t99"
            ) AS "t100" ON "t98"."j" = "t100"."sk"
            GROUP BY "t100"."ss", "t98"."tid"
          ) AS "t101"
          JOIN "__let2" AS "t102" ON "t101"."tid" = "t102"."tt"
          JOIN "__let3" AS "t103" ON "t101"."ss" = "t103"."qs" AND "t102"."eq_id" = "t103"."qe"
          GROUP BY "t101"."ss", "t102"."eq_id"
        ) AS "t105" ON "t97"."s" = "t105"."ts" AND "t97"."eq_id" = "t105"."teq"
      ) AS "t106"
      JOIN "H0" AS "t107" ON "t106"."eq_id" = "t107"."j"
      GROUP BY "t106"."s", "t107"."i"
    ) AS "t109" ON "t96"."s" = "t109"."ps" AND "t96"."k" = "t109"."pk"
  ) AS "t110"), "__let11" AS (SELECT "t125"."s" AS "s", "t125"."k" AS "k", CASE WHEN "t125"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t125"."done" IS DISTINCT FROM 0) THEN "t125"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t125"."it" > 0 AND "t125"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t125"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t125"."num" AS DOUBLE) / CAST("t125"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t125"."v" + "t125"."pv") + CASE WHEN "t125"."it" > 0 AND "t125"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t125"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t125"."num" AS DOUBLE) / CAST("t125"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t125"."vp" + "t125"."pp") END AS "v", CASE WHEN ("t125"."done" IS DISTINCT FROM 0) THEN "t125"."vp" ELSE "t125"."v" END AS "vp", CASE WHEN ("t125"."done" IS DISTINCT FROM 0) THEN "t125"."pp" ELSE "t125"."pv" END AS "pp", CASE WHEN ("t125"."done" IS DISTINCT FROM 0) THEN "t125"."it" ELSE "t125"."it" + 1 END AS "it", CASE WHEN ("t125"."done" IS DISTINCT FROM 0) THEN "t125"."done" WHEN "t125"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t125"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t125"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t111"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t124"."p" END AS "pv", MAX(abs(CASE WHEN "t111"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t124"."p" END)) OVER (PARTITION BY "t111"."s") AS "maxp", SUM(CASE WHEN "t111"."k" >= 1 THEN CASE WHEN "t111"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t124"."p" END * (CASE WHEN "t111"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t124"."p" END - "t111"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t111"."s") AS "num", SUM(CASE WHEN "t111"."k" >= 1 THEN (CASE WHEN "t111"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t124"."p" END - "t111"."pp") * (CASE WHEN "t111"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t124"."p" END - "t111"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t111"."s") AS "den"
    FROM "__let10" AS "t111"
    LEFT OUTER JOIN (
      SELECT "t121"."s" AS "ps", "t122"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t122"."h" * "t121"."f") AS "p"
      FROM (
        SELECT "t112"."s" AS "s", "t112"."eq_id" AS "eq_id", "t112"."k0" + "t112"."k1" * "t112"."q" + "t120"."tv" AS "f"
        FROM "__let1" AS "t112"
        JOIN (
          SELECT "t116"."ss" AS "ts", "t117"."eq_id" AS "teq", SUM(("t117"."c0" + "t117"."c1" * "t118"."q") * exp("t116"."es")) AS "tv"
          FROM (
            SELECT "t115"."ss" AS "ss", "t113"."tid" AS "tid", SUM("t113"."w" * "t115"."sv") AS "es"
            FROM "TERM_W" AS "t113"
            JOIN (
              SELECT "t114"."s" AS "ss", "t114"."k" AS "sk", "t114"."v" AS "sv"
              FROM "__let10" AS "t114"
            ) AS "t115" ON "t113"."j" = "t115"."sk"
            GROUP BY "t115"."ss", "t113"."tid"
          ) AS "t116"
          JOIN "__let2" AS "t117" ON "t116"."tid" = "t117"."tt"
          JOIN "__let3" AS "t118" ON "t116"."ss" = "t118"."qs" AND "t117"."eq_id" = "t118"."qe"
          GROUP BY "t116"."ss", "t117"."eq_id"
        ) AS "t120" ON "t112"."s" = "t120"."ts" AND "t112"."eq_id" = "t120"."teq"
      ) AS "t121"
      JOIN "H0" AS "t122" ON "t121"."eq_id" = "t122"."j"
      GROUP BY "t121"."s", "t122"."i"
    ) AS "t124" ON "t111"."s" = "t124"."ps" AND "t111"."k" = "t124"."pk"
  ) AS "t125"), "__let12" AS (SELECT "t140"."s" AS "s", "t140"."k" AS "k", CASE WHEN "t140"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t140"."done" IS DISTINCT FROM 0) THEN "t140"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t140"."it" > 0 AND "t140"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t140"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t140"."num" AS DOUBLE) / CAST("t140"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t140"."v" + "t140"."pv") + CASE WHEN "t140"."it" > 0 AND "t140"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t140"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t140"."num" AS DOUBLE) / CAST("t140"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t140"."vp" + "t140"."pp") END AS "v", CASE WHEN ("t140"."done" IS DISTINCT FROM 0) THEN "t140"."vp" ELSE "t140"."v" END AS "vp", CASE WHEN ("t140"."done" IS DISTINCT FROM 0) THEN "t140"."pp" ELSE "t140"."pv" END AS "pp", CASE WHEN ("t140"."done" IS DISTINCT FROM 0) THEN "t140"."it" ELSE "t140"."it" + 1 END AS "it", CASE WHEN ("t140"."done" IS DISTINCT FROM 0) THEN "t140"."done" WHEN "t140"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t140"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t140"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t126"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t139"."p" END AS "pv", MAX(abs(CASE WHEN "t126"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t139"."p" END)) OVER (PARTITION BY "t126"."s") AS "maxp", SUM(CASE WHEN "t126"."k" >= 1 THEN CASE WHEN "t126"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t139"."p" END * (CASE WHEN "t126"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t139"."p" END - "t126"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t126"."s") AS "num", SUM(CASE WHEN "t126"."k" >= 1 THEN (CASE WHEN "t126"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t139"."p" END - "t126"."pp") * (CASE WHEN "t126"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t139"."p" END - "t126"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t126"."s") AS "den"
    FROM "__let11" AS "t126"
    LEFT OUTER JOIN (
      SELECT "t136"."s" AS "ps", "t137"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t137"."h" * "t136"."f") AS "p"
      FROM (
        SELECT "t127"."s" AS "s", "t127"."eq_id" AS "eq_id", "t127"."k0" + "t127"."k1" * "t127"."q" + "t135"."tv" AS "f"
        FROM "__let1" AS "t127"
        JOIN (
          SELECT "t131"."ss" AS "ts", "t132"."eq_id" AS "teq", SUM(("t132"."c0" + "t132"."c1" * "t133"."q") * exp("t131"."es")) AS "tv"
          FROM (
            SELECT "t130"."ss" AS "ss", "t128"."tid" AS "tid", SUM("t128"."w" * "t130"."sv") AS "es"
            FROM "TERM_W" AS "t128"
            JOIN (
              SELECT "t129"."s" AS "ss", "t129"."k" AS "sk", "t129"."v" AS "sv"
              FROM "__let11" AS "t129"
            ) AS "t130" ON "t128"."j" = "t130"."sk"
            GROUP BY "t130"."ss", "t128"."tid"
          ) AS "t131"
          JOIN "__let2" AS "t132" ON "t131"."tid" = "t132"."tt"
          JOIN "__let3" AS "t133" ON "t131"."ss" = "t133"."qs" AND "t132"."eq_id" = "t133"."qe"
          GROUP BY "t131"."ss", "t132"."eq_id"
        ) AS "t135" ON "t127"."s" = "t135"."ts" AND "t127"."eq_id" = "t135"."teq"
      ) AS "t136"
      JOIN "H0" AS "t137" ON "t136"."eq_id" = "t137"."j"
      GROUP BY "t136"."s", "t137"."i"
    ) AS "t139" ON "t126"."s" = "t139"."ps" AND "t126"."k" = "t139"."pk"
  ) AS "t140"), "__let13" AS (SELECT "t155"."s" AS "s", "t155"."k" AS "k", CASE WHEN "t155"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t155"."done" IS DISTINCT FROM 0) THEN "t155"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t155"."it" > 0 AND "t155"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t155"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t155"."num" AS DOUBLE) / CAST("t155"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t155"."v" + "t155"."pv") + CASE WHEN "t155"."it" > 0 AND "t155"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t155"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t155"."num" AS DOUBLE) / CAST("t155"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t155"."vp" + "t155"."pp") END AS "v", CASE WHEN ("t155"."done" IS DISTINCT FROM 0) THEN "t155"."vp" ELSE "t155"."v" END AS "vp", CASE WHEN ("t155"."done" IS DISTINCT FROM 0) THEN "t155"."pp" ELSE "t155"."pv" END AS "pp", CASE WHEN ("t155"."done" IS DISTINCT FROM 0) THEN "t155"."it" ELSE "t155"."it" + 1 END AS "it", CASE WHEN ("t155"."done" IS DISTINCT FROM 0) THEN "t155"."done" WHEN "t155"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t155"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t155"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t141"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t154"."p" END AS "pv", MAX(abs(CASE WHEN "t141"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t154"."p" END)) OVER (PARTITION BY "t141"."s") AS "maxp", SUM(CASE WHEN "t141"."k" >= 1 THEN CASE WHEN "t141"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t154"."p" END * (CASE WHEN "t141"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t154"."p" END - "t141"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t141"."s") AS "num", SUM(CASE WHEN "t141"."k" >= 1 THEN (CASE WHEN "t141"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t154"."p" END - "t141"."pp") * (CASE WHEN "t141"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t154"."p" END - "t141"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t141"."s") AS "den"
    FROM "__let12" AS "t141"
    LEFT OUTER JOIN (
      SELECT "t151"."s" AS "ps", "t152"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t152"."h" * "t151"."f") AS "p"
      FROM (
        SELECT "t142"."s" AS "s", "t142"."eq_id" AS "eq_id", "t142"."k0" + "t142"."k1" * "t142"."q" + "t150"."tv" AS "f"
        FROM "__let1" AS "t142"
        JOIN (
          SELECT "t146"."ss" AS "ts", "t147"."eq_id" AS "teq", SUM(("t147"."c0" + "t147"."c1" * "t148"."q") * exp("t146"."es")) AS "tv"
          FROM (
            SELECT "t145"."ss" AS "ss", "t143"."tid" AS "tid", SUM("t143"."w" * "t145"."sv") AS "es"
            FROM "TERM_W" AS "t143"
            JOIN (
              SELECT "t144"."s" AS "ss", "t144"."k" AS "sk", "t144"."v" AS "sv"
              FROM "__let12" AS "t144"
            ) AS "t145" ON "t143"."j" = "t145"."sk"
            GROUP BY "t145"."ss", "t143"."tid"
          ) AS "t146"
          JOIN "__let2" AS "t147" ON "t146"."tid" = "t147"."tt"
          JOIN "__let3" AS "t148" ON "t146"."ss" = "t148"."qs" AND "t147"."eq_id" = "t148"."qe"
          GROUP BY "t146"."ss", "t147"."eq_id"
        ) AS "t150" ON "t142"."s" = "t150"."ts" AND "t142"."eq_id" = "t150"."teq"
      ) AS "t151"
      JOIN "H0" AS "t152" ON "t151"."eq_id" = "t152"."j"
      GROUP BY "t151"."s", "t152"."i"
    ) AS "t154" ON "t141"."s" = "t154"."ps" AND "t141"."k" = "t154"."pk"
  ) AS "t155"), "__let14" AS (SELECT "t170"."s" AS "s", "t170"."k" AS "k", CASE WHEN "t170"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t170"."done" IS DISTINCT FROM 0) THEN "t170"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t170"."it" > 0 AND "t170"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t170"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t170"."num" AS DOUBLE) / CAST("t170"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t170"."v" + "t170"."pv") + CASE WHEN "t170"."it" > 0 AND "t170"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t170"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t170"."num" AS DOUBLE) / CAST("t170"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t170"."vp" + "t170"."pp") END AS "v", CASE WHEN ("t170"."done" IS DISTINCT FROM 0) THEN "t170"."vp" ELSE "t170"."v" END AS "vp", CASE WHEN ("t170"."done" IS DISTINCT FROM 0) THEN "t170"."pp" ELSE "t170"."pv" END AS "pp", CASE WHEN ("t170"."done" IS DISTINCT FROM 0) THEN "t170"."it" ELSE "t170"."it" + 1 END AS "it", CASE WHEN ("t170"."done" IS DISTINCT FROM 0) THEN "t170"."done" WHEN "t170"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t170"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t170"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done"
  FROM (
    SELECT *, CASE WHEN "t156"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t169"."p" END AS "pv", MAX(abs(CASE WHEN "t156"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t169"."p" END)) OVER (PARTITION BY "t156"."s") AS "maxp", SUM(CASE WHEN "t156"."k" >= 1 THEN CASE WHEN "t156"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t169"."p" END * (CASE WHEN "t156"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t169"."p" END - "t156"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t156"."s") AS "num", SUM(CASE WHEN "t156"."k" >= 1 THEN (CASE WHEN "t156"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t169"."p" END - "t156"."pp") * (CASE WHEN "t156"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t169"."p" END - "t156"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t156"."s") AS "den"
    FROM "__let13" AS "t156"
    LEFT OUTER JOIN (
      SELECT "t166"."s" AS "ps", "t167"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t167"."h" * "t166"."f") AS "p"
      FROM (
        SELECT "t157"."s" AS "s", "t157"."eq_id" AS "eq_id", "t157"."k0" + "t157"."k1" * "t157"."q" + "t165"."tv" AS "f"
        FROM "__let1" AS "t157"
        JOIN (
          SELECT "t161"."ss" AS "ts", "t162"."eq_id" AS "teq", SUM(("t162"."c0" + "t162"."c1" * "t163"."q") * exp("t161"."es")) AS "tv"
          FROM (
            SELECT "t160"."ss" AS "ss", "t158"."tid" AS "tid", SUM("t158"."w" * "t160"."sv") AS "es"
            FROM "TERM_W" AS "t158"
            JOIN (
              SELECT "t159"."s" AS "ss", "t159"."k" AS "sk", "t159"."v" AS "sv"
              FROM "__let13" AS "t159"
            ) AS "t160" ON "t158"."j" = "t160"."sk"
            GROUP BY "t160"."ss", "t158"."tid"
          ) AS "t161"
          JOIN "__let2" AS "t162" ON "t161"."tid" = "t162"."tt"
          JOIN "__let3" AS "t163" ON "t161"."ss" = "t163"."qs" AND "t162"."eq_id" = "t163"."qe"
          GROUP BY "t161"."ss", "t162"."eq_id"
        ) AS "t165" ON "t157"."s" = "t165"."ts" AND "t157"."eq_id" = "t165"."teq"
      ) AS "t166"
      JOIN "H0" AS "t167" ON "t166"."eq_id" = "t167"."j"
      GROUP BY "t166"."s", "t167"."i"
    ) AS "t169" ON "t156"."s" = "t169"."ps" AND "t156"."k" = "t169"."pk"
  ) AS "t170")
SELECT "t185"."s" AS "s", "t185"."k" AS "k", CASE WHEN ("t185"."done" IS DISTINCT FROM 0) THEN "t185"."it" ELSE "t185"."it" + 1 END AS "it", CASE WHEN ("t185"."done" IS DISTINCT FROM 0) THEN "t185"."done" WHEN "t185"."maxp" >= CAST(0.0 AS NUMBER(1,1)) AND "t185"."maxp" <= 1.0E-13 THEN 1 WHEN NOT "t185"."maxp" >= CAST(0.0 AS NUMBER(1,1)) THEN -1 ELSE 0 END AS "done", CASE WHEN "t185"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) WHEN ("t185"."done" IS DISTINCT FROM 0) THEN "t185"."v" ELSE (CAST(1.0 AS NUMBER(2,1)) - CASE WHEN "t185"."it" > 0 AND "t185"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t185"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t185"."num" AS DOUBLE) / CAST("t185"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END) * ("t185"."v" + "t185"."pv") + CASE WHEN "t185"."it" > 0 AND "t185"."den" > 1.0E-30 THEN greatest_ignore_nulls(CAST(-5.0 AS NUMBER(2,1)), least_ignore_nulls(CAST(5.0 AS NUMBER(2,1)), CASE WHEN "t185"."den" = 0 THEN CAST(CHR(31) || ('LG#1') || CHR(31) AS DOUBLE) ELSE (CAST("t185"."num" AS DOUBLE) / CAST("t185"."den" AS DOUBLE)) END)) ELSE CAST(0.0 AS NUMBER(1,1)) END * ("t185"."vp" + "t185"."pp") END AS "v"
FROM (
  SELECT *, CASE WHEN "t171"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t184"."p" END AS "pv", MAX(abs(CASE WHEN "t171"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t184"."p" END)) OVER (PARTITION BY "t171"."s") AS "maxp", SUM(CASE WHEN "t171"."k" >= 1 THEN CASE WHEN "t171"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t184"."p" END * (CASE WHEN "t171"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t184"."p" END - "t171"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t171"."s") AS "num", SUM(CASE WHEN "t171"."k" >= 1 THEN (CASE WHEN "t171"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t184"."p" END - "t171"."pp") * (CASE WHEN "t171"."k" = 0 THEN CAST(0.0 AS NUMBER(1,1)) ELSE "t184"."p" END - "t171"."pp") ELSE CAST(0.0 AS NUMBER(1,1)) END) OVER (PARTITION BY "t171"."s") AS "den"
  FROM "__let14" AS "t171"
  LEFT OUTER JOIN (
    SELECT "t181"."s" AS "ps", "t182"."i" + 1 AS "pk", SUM(CAST(0.0 AS NUMBER(1,1)) - "t182"."h" * "t181"."f") AS "p"
    FROM (
      SELECT "t172"."s" AS "s", "t172"."eq_id" AS "eq_id", "t172"."k0" + "t172"."k1" * "t172"."q" + "t180"."tv" AS "f"
      FROM "__let1" AS "t172"
      JOIN (
        SELECT "t176"."ss" AS "ts", "t177"."eq_id" AS "teq", SUM(("t177"."c0" + "t177"."c1" * "t178"."q") * exp("t176"."es")) AS "tv"
        FROM (
          SELECT "t175"."ss" AS "ss", "t173"."tid" AS "tid", SUM("t173"."w" * "t175"."sv") AS "es"
          FROM "TERM_W" AS "t173"
          JOIN (
            SELECT "t174"."s" AS "ss", "t174"."k" AS "sk", "t174"."v" AS "sv"
            FROM "__let14" AS "t174"
          ) AS "t175" ON "t173"."j" = "t175"."sk"
          GROUP BY "t175"."ss", "t173"."tid"
        ) AS "t176"
        JOIN "__let2" AS "t177" ON "t176"."tid" = "t177"."tt"
        JOIN "__let3" AS "t178" ON "t176"."ss" = "t178"."qs" AND "t177"."eq_id" = "t178"."qe"
        GROUP BY "t176"."ss", "t177"."eq_id"
      ) AS "t180" ON "t172"."s" = "t180"."ts" AND "t172"."eq_id" = "t180"."teq"
    ) AS "t181"
    JOIN "H0" AS "t182" ON "t181"."eq_id" = "t182"."j"
    GROUP BY "t181"."s", "t182"."i"
  ) AS "t184" ON "t171"."s" = "t184"."ps" AND "t171"."k" = "t184"."pk"
) AS "t185"