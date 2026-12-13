package org.peekaboot.testingapp.ui;

/** How the browser tests read the hub's scenario cards. */
final class ScenarioHub {

    static final String CARDS = "#scenario-hub .scenario";

    /**
     * A page.evaluate function describing every card as "id -> METHOD path[ body]" or
     * "id -> latest type operation", with "page href" appended after " | " when it opens a page.
     */
    static final String DESCRIBE_CARDS = """
            () => [...document.querySelectorAll('%s')].map(card => {
                const data = name => card.getAttribute('data-' + name);
                const link = card.querySelector('.scenario__page');
                const parts = [];
                if (data('method')) {
                    parts.push([data('method'), data('path'), data('body')].filter(Boolean).join(' '));
                } else if (data('latest-type')) {
                    parts.push('latest ' + data('latest-type') + ' ' + data('latest-operation'));
                }
                if (link) {
                    parts.push('page ' + link.getAttribute('href'));
                }
                return data('scenario') + ' -> ' + parts.join(' | ');
            })
            """.formatted(CARDS);

    private ScenarioHub() {}

    static String card(String id) {
        return "#scenario-" + id;
    }
}
