// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;

import java.nio.file.Path;
import java.util.List;

/** {@link DeployedAccessPoints} on a DuckDB file: a function is a table macro. A reader is in a schema of its own that
 *  holds a table named as the access points' own. */
class DeployedAccessPointsDuckDbTest extends DeployedAccessPoints {

    private int databases;
    private final java.util.Map<String, Path> paths = new java.util.HashMap<>();

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    @Override
    Db database() {
        Path file = dir.resolve("deployed-" + ++databases + ".duckdb");
        String body = "type: DuckDB; specification: DuckDB { path: '" + file.toString().replace('\\', '/') + "'; }; auth: Test;";
        paths.put(body, file);
        return new Db(body, "t", null);
    }

    @Override
    List<String> read(Project p, String zone, String sql) {
        return read(p, java.util.Map.of("TimeZone", "'" + zone + "'", "schema", "'elsewhere'"), sql);
    }

    /** {@code sql}'s rows read by a connection of its own, which has each of {@code set} and a table of its own named as
     *  the access points' is. */
    private List<String> read(Project p, java.util.Map<String, String> set, String sql) {
        Sessions.releaseKeptFiles();
        try (Sessions.Session reader = TestBackends.platformFileSession(paths.get(p.database.body()))) {
            Fixture asked = Fixture.on(reader, DatabaseType.DuckDB);
            asked.execute("CREATE SCHEMA IF NOT EXISTS elsewhere");
            asked.execute("CREATE TABLE IF NOT EXISTS elsewhere.TRADE (ID BIGINT)");
            set.forEach((name, value) -> asked.execute("SET " + name + " = " + value));
            return asked.texts(sql).stream().map(r -> String.join(",", r)).toList();
        }
    }

    @Override
    String named(String name, String value) {
        return name + " := " + value;
    }

    @Override
    String list(String... values) {
        return "[" + String.join(", ", values) + "]";
    }

    @Override
    String emptyList() {
        return "[]";
    }

    @Override
    String unmarked(String name) {
        return "COMMENT ON MACRO TABLE " + name + " IS NULL";
    }

    /** {@inheritDoc} A DuckDB file's reader is whatever program opens it. Its own sort says its direction and where no
     *  value goes, as its settings would otherwise. */
    @Override
    List<String> readAsAStranger(Project p, String zone, List<String> columns, String from) {
        return read(p, strangers(zone), "SELECT " + String.join(", ", columns) + " FROM " + from + " ORDER BY 1 ASC NULLS LAST");
    }

    /** {@inheritDoc} What a DuckDB reader has without asking: its machine's time zone and calendar, and the schema it
     *  works in. */
    @Override
    java.util.Map<String, String> strangers(String zone) {
        java.util.Map<String, String> set = new java.util.LinkedHashMap<>();
        set.put("TimeZone", "'" + zone + "'");
        set.put("Calendar", "'japanese'");
        set.put("schema", "'elsewhere'");
        set.put("search_path", "'elsewhere'");
        return set;
    }

    /** A text read as a date, with a time, a zone or neither, is to every reader what lite's own read has; a function's
     *  argument too. */
    @org.junit.jupiter.api.Test
    void aTextReadAsADateIsOneMomentToEveryReader() throws Exception {
        String read = "->filter(x|$x.DAY->isNotEmpty())->extend(~[T: x|$x.DAY->toOne()->toString()])"
                + "->extend(~[A: x|parseDate($x.T)->toString(), B: x|parseDate($x.T + 'T10:11:12.5')->toString(),"
                + " C: x|parseDate($x.T + 'T10:11:12+05:00')->toString()])";
        Project p = new Project(database(), "dated: LH(|" + FILL + read + "->select(~[ID, A, B, C])), since: LH(t: String[1]|"
                + FILL + "->filter(x|$x.DAY->isNotEmpty())->filter(x|$x.DAY->toOne() >= parseDate($t))->select(~[ID]))");
        p.load("Fills", "FILL", FILLS);
        p.deploy();
        List<String> lites = inOrder(p.query("|#P{" + p.point("dated") + "}#"));
        List<String> since = List.of("5", "6", "8");
        org.junit.jupiter.api.Assertions.assertTrue(lites.getFirst().startsWith("1,2026-12-01 00:00:00,2026-12-01 10:11:12.5,"),
                lites.getFirst());
        org.junit.jupiter.api.Assertions.assertEquals(since, inOrder(p.query("|#P{" + p.point("since") + "('2026-12-03')}#")));
        for (String zone : ZONES) {
            org.junit.jupiter.api.Assertions.assertEquals(lites, inOrder(readAsAStranger(p, zone, List.of("ID", "A", "B", "C"),
                    p.deployed("dated"))), zone);
            org.junit.jupiter.api.Assertions.assertEquals(since, inOrder(readAsAStranger(p, zone, List.of("ID"), called(
                    p.deployed("since"), "'2026-12-03'"))), zone);
        }
        String none = String.valueOf(org.junit.jupiter.api.Assertions.assertThrows(com.legend.error.DataError.class, () ->
                p.read(UTC, "ID", called(p.deployed("since"), "CAST(NULL AS VARCHAR)"))).getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(none.contains("no value is given for t, which takes one"), none);
    }

    /** A sort inside a view's text, a window's, an as-of join's, a percentile's or a page's, is lite's for a reader whose
     *  session sorts the other way and puts no value first. */
    @org.junit.jupiter.api.Test
    void theSortsInsideATextAreLitesWhateverOrderItsReaderHas() throws Exception {
        Project p = new Project(database(), points());
        loadPoints(p, "TS,SYMBOL,DATA\n2026-12-22 09:30:00,AB,\n");
        p.deploy();
        for (String point : shapes().keySet()) {
            org.junit.jupiter.api.Assertions.assertEquals(inOrder(p.query("|#P{" + p.point(point) + "}#")), inOrder(read(p,
                    java.util.Map.of("default_order", "'DESC'", "default_null_order", "'NULLS_FIRST_ON_ASC_LAST_ON_DESC'"),
                    "SELECT ROW_TEXT FROM " + p.deployed(point))), point);
        }
    }

    @Override
    java.util.Map<String, String> settings(Project p) throws Exception {
        p.load(TRADES);
        Sessions.releaseKeptFiles();
        try (Sessions.Session reader = TestBackends.platformFileSession(paths.get(p.database.body()))) {
            java.util.Map<String, String> all = new java.util.LinkedHashMap<>();
            Fixture.on(reader, DatabaseType.DuckDB).texts("SELECT name FROM duckdb_settings()").forEach(r -> all.put(r.getFirst(), ""));
            return all;
        }
    }

    /** {@inheritDoc} The settings by which a reader's own session changes how DuckDB reads or evaluates every text of
     *  SQL. A DuckDB file keeps no setting, and no account, database or role gives a reader one: only the reader's own
     *  program sets it, or the startup file of the reader's own shell, for every query it runs, a view's with them.
     *  DuckDB takes others of the kind that it does not list ({@code error_on_division_by_zero} among them), and the
     *  same holds of those. */
    @Override
    java.util.Map<String, String> theReadersOwn() {
        String asked = "a statement of the reader's own has DuckDB read or evaluate every text of SQL another way";
        java.util.Map<String, String> own = new java.util.LinkedHashMap<>();
        for (String name : List.of("default_collation", "current_dialect", "active_grammar_extensions", "default_order",
                "default_null_order", "null_order", "integer_division", "ieee_floating_point_ops",
                "order_by_non_integer_literal", "scalar_subquery_error_on_multiple_rows", "preserve_identifier_case",
                "disable_timestamptz_casts", "dialect_compatibility_mode")) {
            own.put(name, asked);
        }
        return own;
    }

    @Override
    java.util.Map<String, List<String>> changeNoAnswer() {
        return java.util.Map.of(
                "the order of rows that no sort puts in one, which is no answer", List.of("preserve_insertion_order"),
                "whether a statement is taken or refused, and how a refusal or a plan is shown", names("""
                    warnings_as_errors errors_as_json max_expression_depth max_execution_time pivot_limit
                    lock_configuration enable_external_access allowed_configs allowed_directories allowed_paths
                    disabled_filesystems access_mode immediate_transaction_mode
                    current_transaction_invalidation_policy default_transaction_invalidation_policy
                    disable_database_invalidation show_behavior explain_output catalog_error_max_schemas
                """),
                "how DuckDB reads and writes other files and other formats, and what a new view or a sign-in is given: a"
                        + " view's text reads lite's own tables, of no geometry", names("""
                    binary_as_string parquet_can_have_nan parquet_metadata_cache parquet_prefetch_column_gap
                    parquet_use_page_index disable_parquet_prefetching prefetch_all_parquet_files
                    enable_geoparquet_conversion json_geometry_format ignore_unknown_crs
                    geometry_minimum_shredding_size file_search_path arrow_large_buffer_size
                    arrow_lossless_conversion arrow_output_list_view arrow_output_version enable_view_dependencies
                    enable_macro_dependencies user username password
                """),
                "how DuckDB stores, uses memory and threads, plans a query, loads extensions, reaches a network, logs and"
                        + " reports its own work", names("""
                    allocator_background_threads allocator_bulk_deallocation_flush_threshold
                    allocator_flush_threshold allow_community_extensions allow_extension_repositories
                    allow_extensions_metadata_mismatch allow_parser_override_extension allow_persistent_secrets
                    allow_unredacted_secrets allow_unsigned_extensions approximate_join_order_threshold
                    asof_loop_join_threshold async_threads auto_checkpoint_skip_wal_threshold
                    autoinstall_extension_repository autoinstall_known_extensions autoload_known_extensions
                    block_allocator_memory cache_local_files checkpoint_on_detach checkpoint_threshold
                    custom_extension_repository custom_user_agent debug_checkpoint_scan_sleep_ms default_block_size
                    default_secret_storage disabled_compression_methods disabled_log_types disabled_optimizers
                    duckdb_api dynamic_or_filter_threshold enable_external_file_cache enable_fsst_vectors
                    enable_http_metadata_cache enable_logging enable_optimistic_write enable_optimizer
                    enable_profiling enable_progress_bar enable_progress_bar_print enabled_log_types
                    extension_directories extension_repository_directory external_file_cache_local_max_block_size
                    external_file_cache_remote_max_block_size external_file_cache_remote_min_block_size
                    external_file_cache_request_sizing external_file_cache_spill external_threads force_compression
                    fsync_mode home_directory http_client_pool_capacity http_proxy http_proxy_password
                    http_proxy_username http_retry_quota_throttled http_retry_throttled_wait_ms
                    index_scan_max_count index_scan_percentage initial_column_segment_size
                    late_materialization_max_rows log_query_path logging_level logging_mode logging_sink max_memory
                    max_streaming_buffer_size max_temp_directory_size max_vacuum_tasks memory_limit
                    merge_join_threshold nested_loop_join_threshold operator_memory_limit
                    ordered_aggregate_threshold partitioned_write_flush_threshold partitioned_write_max_open_files
                    perfect_ht_threshold pin_threads pivot_filter_threshold prefer_range_joins profile_output
                    profiling_coverage profiling_output profiling_renderer_settings progress_bar_time
                    read_ahead_depth redact_http_logs scheduler_process_partial secret_directory
                    standard_vector_size storage_block_prefetch storage_compatibility_version streaming_buffer_size
                    temp_directory temp_file_encryption threads tracked_metrics validate_external_file_cache
                    variant_minimum_shredding_size wal_autocheckpoint wal_autocheckpoint_entries worker_threads
                    write_buffer_row_group_count write_buffer_row_group_memory_limit zstd_min_string_length
                """));
    }

    private static List<String> names(String listed) {
        return List.of(listed.strip().split("\\s+"));
    }
}
