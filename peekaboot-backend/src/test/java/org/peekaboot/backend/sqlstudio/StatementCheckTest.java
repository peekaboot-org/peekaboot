package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Set;
import net.osslabz.jdbc.DatabaseProduct;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class StatementCheckTest {

    private static final Set<DatabaseProduct> SEPARATOR_IS_OPTIONAL =
            EnumSet.of(DatabaseProduct.HSQLDB, DatabaseProduct.SQLSERVER, DatabaseProduct.UNKNOWN);

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "select 1; | select 1",
                "select 1;; | select 1",
                "select 1 ; ; | select 1",
                "select 1; -- done | select 1",
                "select 1; /* done; */ ; | select 1",
                "select ';' | select ';'",
                "select 1 /* ; */ | select 1 /* ; */",
                "select $$a;b$$ | select $$a;b$$",
                "select \"a;b\" from t | select \"a;b\" from t"
            })
    void keepsTheOneStatementWithoutItsSeparator(String sql, String expected) {
        assertThat(StatementCheck.check(sql, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new CheckedStatement(expected, "SELECT", StatementKind.QUERY, false));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/* x */ (select 1)",
                "-- x\nselect 1",
                "((select 1) union (select 2))",
                "\r\n\tSeLeCt 1",
                "{select 1}"
            })
    void readsTheKeywordPastCommentsAndParentheses(String sql) {
        CheckedStatement checked = StatementCheck.check(sql, DatabaseProduct.POSTGRESQL);

        assertThat(checked.keyword()).isEqualTo("SELECT");
        assertThat(checked.kind()).isEqualTo(StatementKind.QUERY);
    }

    @ParameterizedTest
    @CsvSource({
        "SELECT, QUERY",
        "WITH, QUERY",
        "VALUES, QUERY",
        "TABLE, QUERY",
        "SHOW, QUERY",
        "DESCRIBE, QUERY",
        "DESC, QUERY",
        "EXPLAIN, QUERY",
        "INSERT, CHANGE",
        "UPDATE, CHANGE",
        "DELETE, CHANGE",
        "MERGE, CHANGE",
        "REPLACE, CHANGE",
        "CREATE, DDL",
        "ALTER, DDL",
        "DROP, DDL",
        "TRUNCATE, DDL",
        "COMMENT, DDL",
        "RENAME, DDL",
        "GRANT, OTHER",
        "ANALYZE, OTHER",
        "CALL, OTHER",
        "PREPARE, OTHER",
        "SET, OTHER"
    })
    void theFirstKeywordDecidesTheKind(String keyword, StatementKind kind) {
        assertThat(StatementCheck.check(keyword + " x", DatabaseProduct.POSTGRESQL))
                .isEqualTo(new CheckedStatement(keyword + " x", keyword, kind, kind == StatementKind.CHANGE));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "with x as (insert into t values (1) returning id) select * from x",
                "with x as materialized ( /* new */ Delete from t returning id) select * from x",
                "with x as (select 1), y as (update t set id = 2 returning id) select * from x, y",
                "with x as (merge into t using u on t.id = u.id when matched then delete returning t.id) select 1",
                "with x as (select 1) insert into t select * from x returning id",
                "/* x */ WITH x AS (SELECT 1) UPDATE t SET id = 2"
            })
    void aWithThatHoldsAChangeIsToldFromOneThatReads(String sql) {
        CheckedStatement checked = StatementCheck.check(sql, DatabaseProduct.POSTGRESQL);

        assertThat(checked.changesRows()).isTrue();
        assertThat(checked.kind()).isEqualTo(StatementKind.QUERY);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "with x as (select * from t for update) select * from x",
                "with x as (select 1) select * from t for no key update skip locked",
                "with x as (select 'insert into t', $$delete from t$$) select * from x",
                "with x as (select 1 /* update t */) select * from x -- merge into t",
                "with x as (select \"delete\", t.update from t) select * from x",
                "with x as (select insert('Quadratic', 3, 4, 'What')) select * from x",
                "with x as (select inserted, last_update from t) select * from x",
                "with x as (select 1) select * from t inner merge join u on t.id = u.id",
                "select * from t for update"
            })
    void aQueryThatNamesAChangeOnlyReads(String sql) {
        assertThat(StatementCheck.check(sql, DatabaseProduct.POSTGRESQL).changesRows())
                .isFalse();
    }

    /** What the answer says goes by the product's own reading. The checks go on refusing what is read in two ways. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '^',
            value = {
                "POSTGRESQL | with x as (select tags[1] t from u) select * from x where t = 'update'",
                "H2         | with x as (select tags[1] t from u) select * from x where t = 'update'",
                "POSTGRESQL | with x as (select doc #>> '{a}' t from u) select * from x where t = 'update'",
                "POSTGRESQL | with x as (select doc #> '{a}' t from u) select * from x /* delete */",
                "POSTGRESQL | with x as (select * from u where t ~ '\\d') select * from x where t = 'update'",
                "MYSQL      | with x as (select 1) # delete<br> select * from x",
                "MARIADB    | with x as (select 1) select * from x # it's a delete",
                "MYSQL      | with x as (select 'it\\'s') select * from x where t = 'delete'",
                "MYSQL      | with x as (select \"it\\\"s\") select * from x where t = 'delete'",
            })
    void aWithThatOnlyReadsIsNoChangeWhereDialectsDiffer(DatabaseProduct product, String sql) {
        assertThat(StatementCheck.check(sql.replace("<br>", "\n"), product).changesRows())
                .isFalse();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '^',
            value = {
                "POSTGRESQL | with x as (select tags[1] from u), y as (delete from t returning id) select * from x",
                "POSTGRESQL | with x as (select '\\' a), y as (delete from t returning id) select 'b' from x",
                "POSTGRESQL | with x as (select a # 1 from u), y as (delete from t returning id) select * from x",
                "MYSQL      | with x as (select 1) # it's<br> delete from t",
                "MYSQL      | with x as (select 'it\\'s') delete from t where a = 'b'",
                "MYSQL      | with x as (select 1) /*! delete */ from t",
                "UNKNOWN    | with x as (select tags[1] t from u) select * from x where t = 'update'",
                "UNKNOWN    | with x as (select 1) select * from x # delete",
            })
    void aChangeIsFoundBehindWhatDialectsReadDifferently(DatabaseProduct product, String sql) {
        assertThat(StatementCheck.check(sql.replace("<br>", "\n"), product).changesRows())
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "explain select 1; insert into t values (1)",
                "select ';'; delete from t",
                "select 1 /* ; */; delete from t",
                "select $$;$$; delete from t",
                "select \"a;b\" from t; delete from t",
                "select 1 -- x\n; delete from t",
                "; delete from t",
                "select 1; 'x'"
            })
    void refusesASecondStatement(String sql) {
        assertRefused(sql, DatabaseProduct.POSTGRESQL, "one statement");
    }

    @Test
    void refusesASeparatorInTextThatReadsDifferentlyPerDialect() {
        assertRefused("select 'a\\'; drop table t; --'", DatabaseProduct.UNKNOWN, "cannot tell");
        assertRefused("select 1; # drop table t", DatabaseProduct.POSTGRESQL, "cannot tell");
        assertRefused("with x as (select a[1]) select '; delete'", DatabaseProduct.POSTGRESQL, "cannot tell");
        assertRefused("with x as (select 1) select 2 # ; it is", DatabaseProduct.MYSQL, "cannot tell");
        assertRefused("select tags[1], 'x' commit", DatabaseProduct.UNKNOWN, "transaction");
        assertRefused("select 1 /*! ; delete from t */", DatabaseProduct.MYSQL, "cannot tell");
    }

    /** The masker reads past a LIKE's escape character. Here that reading would let the text behind it through. */
    @Test
    void anEscapeCharacterMakesNoSeparatorBehindItCertain() {
        String sql = "select 1 where a like 'x' escape '\\' || '; commit; '";
        assertRefused(sql, DatabaseProduct.POSTGRESQL, "cannot tell");
        assertRefused(sql, DatabaseProduct.H2, "cannot tell");
        assertRefused(sql, DatabaseProduct.UNKNOWN, "cannot tell");
        assertRefused(sql.replace("\\", "\\\\"), DatabaseProduct.MYSQL, "cannot tell");
        assertRefused("select 1 where a like 'x' escape '\\'; commit", DatabaseProduct.POSTGRESQL, "cannot tell");
        assertRefused("select 1 where a like 'x' escape '\\' commit", DatabaseProduct.SQLSERVER, "transaction");
    }

    @Test
    void textWithoutAnInnerSeparatorNeedsNoCertainReading() {
        String sql = "select 'a\\' drop table t --'";

        assertThat(StatementCheck.check(sql, DatabaseProduct.MYSQL).sql()).isEqualTo(sql);
        assertThat(StatementCheck.check("select 'a\\';", DatabaseProduct.UNKNOWN))
                .isEqualTo(new CheckedStatement("select 'a\\'", "SELECT", StatementKind.QUERY, false));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "commit",
                "COMMIT WORK",
                "rollback",
                "begin",
                "start  transaction",
                "start /* x */ transaction",
                "savepoint a",
                "release savepoint a",
                "end",
                "abort",
                "prepare transaction 'x'",
                "set autocommit=1",
                "SET SESSION TRANSACTION READ WRITE",
                "set transaction read write",
                "set @@autocommit = 1",
                "set session autocommit=1",
                "set/**/autocommit=1",
                "set sql_mode='', `autocommit`=1",
                "set session characteristics as transaction read write",
                "set transaction_read_only = off",
                "save tran a",
                "xa commit 'x'",
                "/* x */ commit",
                "-- x\ncommit;",
                "(commit)"
            })
    void refusesTransactionControl(String sql) {
        for (DatabaseProduct product : DatabaseProduct.values()) {
            assertRefused(sql, product, "transaction");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MYSQL", "MARIADB", "UNKNOWN"})
    void readsAnExecutableCommentAsCode(DatabaseProduct product) {
        assertRefused("/*! COMMIT */", product, "transaction");
        assertRefused("/*!50000 commit */", product, "transaction");
        assertRefused("/*!50000commit*/", product, "transaction");
        assertRefused("/*M! commit */", product, "transaction");
        assertRefused("/*M!100100 commit */", product, "transaction");
        assertRefused("/*!50000 set */ autocommit = 1", product, "transaction");
        assertRefused("set /*!50000 autocommit */ = 1", product, "transaction");
        assertThat(StatementCheck.check("/*!50000 select 1 */", product).keyword())
                .isEqualTo("SELECT");
    }

    /** A server older than the version in the comment skips its body, so either reading may run. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MYSQL", "MARIADB", "UNKNOWN"})
    void refusesAnExecutableCommentThatHidesTheRealKeyword(DatabaseProduct product) {
        assertRefused("/*!99999 select */ commit", product, "transaction");
        assertRefused("/*!99999 select */ /*!50000 commit */", product, "transaction");
        assertRefused("/*!99999 select */ drop table t", product, "cannot tell");
        assertRefused("/*! -- x */ select 1\ncommit */", product, "cannot tell");
        assertRefused("/*! commit", product, "cannot tell");
    }

    @Test
    void anExecutableCommentIsAPlainCommentElsewhere() {
        assertThat(StatementCheck.check("/*! commit */ select 1", DatabaseProduct.POSTGRESQL)
                        .keyword())
                .isEqualTo("SELECT");
        assertRefused("/*! select */ commit", DatabaseProduct.POSTGRESQL, "transaction");
    }

    /** Text before the first keyword that a dialect may read as a comment or a blank hides that keyword. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "# x\ncommit",
                "// x\ncommit",
                "\u00a0commit",
                "-- x\rcommit\nselect 1",
                "/* /* */ commit /* */ */ select 1",
                "/* unterminated",
                "1"
            })
    void refusesTextWhoseFirstKeywordCannotBeRead(String sql) {
        assertRefused(sql, DatabaseProduct.UNKNOWN, "cannot tell");
    }

    /** HSQLDB and SQL Server run a second statement that no semicolon separates; an unknown product may be either. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"HSQLDB", "SQLSERVER", "UNKNOWN"})
    void refusesTransactionControlBehindAStatementThatNeedsNoSeparator(DatabaseProduct product) {
        assertRefused("insert into t values (1) commit", product, "transaction");
        assertRefused("insert into t values (1) /* x */ COMMIT work", product, "transaction");
        assertRefused("select 1commit", product, "transaction");
        assertRefused("select 0xrollback", product, "transaction");
        assertRefused("select 'a\\b' commit", product, "transaction");
        assertRefused("select 1 rollback", product, "transaction");
        assertRefused("select 1 from t join u on 'x' commit", product, "transaction");
        assertRefused("select 1 from t join u on \"x\" commit", product, "transaction");
        assertRefused("select 1 begin  tran", product, "transaction");
        assertRefused("select 1 begin distributed transaction", product, "transaction");
        assertRefused("select 1 begin/**/tran", product, "transaction");
        assertRefused("select 1 save tran a", product, "transaction");
        assertRefused("select 1 set autocommit true", product, "transaction");
        assertRefused("select 1 set implicit_transactions off delete from t", product, "transaction");
    }

    /** T-SQL's {@code SET ... ON} may stand before a COMMIT; only a temporary table's {@code ON COMMIT} clause is none. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"HSQLDB", "SQLSERVER", "UNKNOWN"})
    void refusesACommitBehindASetOption(DatabaseProduct product) {
        assertRefused("insert into t values (1) set nocount on commit", product, "transaction");
        assertRefused("delete from t\nset nocount on\ncommit", product, "transaction");
        assertRefused("select 1 set identity_insert t on commit", product, "transaction");
        assertRefused("select 1 set nocount on commit delete from t", product, "transaction");
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"HSQLDB", "SQLSERVER", "UNKNOWN"})
    void aHiddenStatementThatMayNotRollBackNeedsTheCommitOption(DatabaseProduct product) {
        for (String hidden : new String[] {
            "create table x (id int)",
            "alter table t add b int",
            "drop table t",
            "truncate  table t",
            "grant select on t to u",
            "comment on table t is 'x'",
            "comment on column t.a is 'x'",
            "exec('commit')",
            "execute p",
            "revoke select on t from u restrict",
            "shutdown",
            "checkpoint",
            "kill 52",
            "dbcc checkident('t', reseed, 1)",
            "reconfigure",
            "set database default table type cached",
            "set table t read only",
            "set property \"sql.enforce_types\" true",
            "set files log true",
            "set files script format text",
            "set files defrag 0",
            "set password 'x'",
            "backup database to 'x' blocking",
            "perform export script for database structure to 'x'"
        }) {
            assertThat(StatementCheck.check("insert into t values (1) " + hidden, product)
                            .kind())
                    .as(hidden)
                    .isEqualTo(StatementKind.OTHER);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"HSQLDB", "SQLSERVER", "UNKNOWN"})
    void aSetTheStatementDoesNotOwnNeedsTheCommitOption(DatabaseProduct product) {
        assertKind("update t set a = 1 set files log true", product, StatementKind.OTHER);
        assertKind("insert into t(id)values(1) set files log true", product, StatementKind.OTHER);
        assertKind(
                "merge into t using u on t.id = u.id when matched then update set a = 1 set files log true",
                product,
                StatementKind.OTHER);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "update t set a = 1 | CHANGE",
                "merge into t using u on t.id = u.id when matched then update set a = 1 when not matched by source then update set a = 2 | CHANGE",
                "with c as (select a from t) update c set a = 1 | QUERY",
                "explain plan for update t set a = 1 | QUERY",
                "insert into t set a = 1 | CHANGE",
                "insert ignore into s.t set a = 1 on duplicate key update a = 2 | CHANGE",
                "replace into t set a = 1 | CHANGE",
                "insert into t (id) values (1) on conflict (id) do update set a = 1 | CHANGE"
            })
    void aSetThatBelongsToTheStatementHidesNone(String sql, StatementKind kind) {
        for (DatabaseProduct product : SEPARATOR_IS_OPTIONAL) {
            assertKind(sql, product, kind);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "alter table t drop column c",
                "alter table t alter column c int",
                "create or alter view v as select 1 a",
                "create table x (id int references t on delete set null)",
                "create global temporary table x (id int) on commit preserve rows",
                "create global temporary table x (id int) on commit delete rows",
                "create temporary table x (id int) on commit drop"
            })
    void aClauseOfADdlStatementHidesNone(String sql) {
        for (DatabaseProduct product : SEPARATOR_IS_OPTIONAL) {
            assertKind(sql, product, StatementKind.DDL);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"HSQLDB", "SQLSERVER", "UNKNOWN"})
    void ordinaryNamesAndTextHideNoStatement(DatabaseProduct product) {
        assertThat(StatementCheck.check(
                                "select 'commit', last_commit_date, created, comment, script, truncate(a, 1) /* drop */"
                                        + " from transaction -- commit",
                                product)
                        .kind())
                .isEqualTo(StatementKind.QUERY);
        assertThat(StatementCheck.check("create table x (id int)", product).kind())
                .isEqualTo(StatementKind.DDL);
        assertKind("select * from post join comment on comment.post_id = post.id", product, StatementKind.QUERY);
        assertKind("update setting set property = 'x' where id = 1", product, StatementKind.CHANGE);
    }

    @Test
    void aQuotedNameHidesNoStatement() {
        assertThat(StatementCheck.check("select [commit], \"drop\" from t", DatabaseProduct.SQLSERVER)
                        .kind())
                .isEqualTo(StatementKind.QUERY);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "create table x (id int)",
                "grant select on t to u",
                "analyze table t",
                "call p()",
                "drop table t"
            })
    void withoutCommitRefusesWhatMayNotRollBack(String sql) {
        CheckedStatement checked = StatementCheck.check(sql, DatabaseProduct.MYSQL);

        assertThatThrownBy(() -> checked.requireAllowed(false, true))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessageContaining("Commit changes");
    }

    @Test
    void withoutCommitAllowsWhatRollsBack() {
        assertAllowed("select 1", false, true);
        assertAllowed("delete from t", false, true);
        assertAllowed("create table x (id int)", false, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"grant select on t to u", "analyze table t", "call p()"})
    void withoutCommitRefusesOtherStatementsEvenWhereDdlRollsBack(String sql) {
        CheckedStatement checked = StatementCheck.check(sql, DatabaseProduct.POSTGRESQL);

        assertThatThrownBy(() -> checked.requireAllowed(false, false))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessageContaining("Commit changes");
    }

    @ParameterizedTest
    @ValueSource(strings = {"select 1", "delete from t", "create table x (id int)", "call p()"})
    void withCommitEveryKindIsAllowed(String sql) {
        assertAllowed(sql, true, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  \n", ";", " ; ;", "-- x", "/* x */", "/* ; */ -- y", "/* x */;"})
    void refusesTextWithoutAStatement(String sql) {
        assertThatThrownBy(() -> StatementCheck.check(sql, DatabaseProduct.POSTGRESQL))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("Enter a statement.");
    }

    private static void assertRefused(String sql, DatabaseProduct product, String reason) {
        assertThatThrownBy(() -> StatementCheck.check(sql, product))
                .as("%s on %s", sql, product)
                .isInstanceOf(StatementRefusedException.class)
                .hasMessageContaining(reason);
    }

    private static void assertKind(String sql, DatabaseProduct product, StatementKind kind) {
        assertThat(StatementCheck.check(sql, product).kind())
                .as("%s on %s", sql, product)
                .isEqualTo(kind);
    }

    private static void assertAllowed(String sql, boolean commit, boolean ddlCommits) {
        CheckedStatement checked = StatementCheck.check(sql, DatabaseProduct.POSTGRESQL);

        assertThatCode(() -> checked.requireAllowed(commit, ddlCommits)).doesNotThrowAnyException();
    }
}
