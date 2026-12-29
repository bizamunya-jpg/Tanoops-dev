package co.tano.tanoops.ui.wizard;

/**
 * A page's side of the wizard. Pages are created once and kept, so going Back keeps what
 * was typed.
 */
interface WizardPage {

    /** Called once, right after the page is loaded. */
    void attach(Wizard wizard);

    /** Each time the page is shown. The shell has reset Next to enabled and Retry to hidden. */
    default void shown() {
    }

    /** Next was pressed: validate, maybe do work, and call {@code proceed} to move on (or don't). */
    default void next(Runnable proceed) {
        proceed.run();
    }
}
