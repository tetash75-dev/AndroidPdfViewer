package com.github.barteksc.sample;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;
import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.os.BundleCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.github.barteksc.pdfviewer.PDFView;
import com.github.barteksc.pdfviewer.listener.OnLoadCompleteListener;
import com.github.barteksc.pdfviewer.listener.OnPageChangeListener;
import com.github.barteksc.pdfviewer.listener.OnPageErrorListener;
import com.github.barteksc.pdfviewer.scroll.DefaultScrollHandle;
import com.github.barteksc.pdfviewer.util.FitPolicy;
import com.shockwave.pdfium.PdfDocument;
import com.shockwave.pdfium.PdfPasswordException;

import java.util.List;

public class PDFViewActivity extends AppCompatActivity implements
        OnPageChangeListener, OnLoadCompleteListener, OnPageErrorListener {

    private static final String TAG = PDFViewActivity.class.getSimpleName();

    private static final String SAMPLE_FILE = "sample.pdf";
    private static final String STATE_URI = "uri";
    private static final String STATE_PAGE = "page";

    /** Keeps the password of the open PDF in memory across rotation, never on disk */
    public static class PasswordHolder extends ViewModel {
        String password;
    }

    private PDFView pdfView;
    private PasswordHolder passwordHolder;
    private Uri uri;
    private int pageNumber = 0;
    private String pdfFileName;

    private final ActivityResultLauncher<Intent> filePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    releaseFilePermission(uri);
                    uri = result.getData().getData();
                    takeFilePermission(uri);
                    passwordHolder.password = null;
                    pageNumber = 0;
                    displayFromUri(uri);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Android 15+ always draws edge-to-edge, so do it everywhere and pad for the system bars.
        // Dark icons on the light toolbar; old Android versions that only have light icons get a dark scrim.
        int darkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b);
        EdgeToEdge.enable(this,
                SystemBarStyle.light(Color.TRANSPARENT, darkScrim),
                SystemBarStyle.light(Color.TRANSPARENT, darkScrim));
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setSupportActionBar(findViewById(R.id.toolbar));

        View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        pdfView = findViewById(R.id.pdfView);
        pdfView.setBackgroundColor(Color.LTGRAY);
        passwordHolder = new ViewModelProvider(this).get(PasswordHolder.class);

        if (savedInstanceState != null) {
            uri = BundleCompat.getParcelable(savedInstanceState, STATE_URI, Uri.class);
            pageNumber = savedInstanceState.getInt(STATE_PAGE);
        }

        if (uri != null) {
            displayFromUri(uri);
        } else {
            displayFromAsset(SAMPLE_FILE);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putParcelable(STATE_URI, uri);
        outState.putInt(STATE_PAGE, pageNumber);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.options, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.goToPage) {
            showGoToPageDialog();
            return true;
        } else if (item.getItemId() == R.id.pickFile) {
            launchPicker();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void showGoToPageDialog() {
        int pageCount = pdfView.getPageCount();
        if (pageCount == 0) {
            return;
        }

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setSingleLine(true);
        input.setHint(getString(R.string.go_to_page_hint, pageCount));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.go_to_page)
                .setView(wrapWithMargin(input))
                .setPositiveButton(R.string.go, (d, which) -> goToPage(input.getText().toString(), pageCount))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        showInputDialog(dialog, input, () -> goToPage(input.getText().toString(), pageCount));
    }

    /** Shows a dialog with a text field, running the action on the keyboard's action key or Enter */
    private void showInputDialog(AlertDialog dialog, EditText input, Runnable action) {
        input.setOnEditorActionListener((v, actionId, event) -> {
            // the on-screen keyboard sends its action, a hardware keyboard sends Enter key events
            boolean enterKey = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (actionId == input.getImeOptions() || enterKey) {
                if (!enterKey || event.getAction() == KeyEvent.ACTION_DOWN) {
                    action.run();
                    dialog.dismiss();
                }
                return true;
            }
            return false;
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
        input.requestFocus();
    }

    private FrameLayout wrapWithMargin(EditText input) {
        FrameLayout container = new FrameLayout(this);
        int margin = Math.round(20 * getResources().getDisplayMetrics().density);
        container.setPadding(margin, margin / 2, margin, 0);
        container.addView(input);
        return container;
    }

    private void showPasswordDialog(boolean wrongPassword) {
        EditText input = new EditText(this);
        // single line first: it replaces the text transformation, which would unmask the password
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setHint(R.string.password_hint);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.password_title)
                .setView(wrapWithMargin(input))
                .setPositiveButton(R.string.open, (d, which) -> openWithPassword(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, (d, which) -> closeLockedFile())
                .setOnCancelListener(d -> closeLockedFile());
        if (wrongPassword) {
            builder.setMessage(R.string.password_wrong);
        }
        AlertDialog dialog = builder.create();
        showInputDialog(dialog, input, () -> openWithPassword(input.getText().toString()));
    }

    private void openWithPassword(String password) {
        passwordHolder.password = password;
        if (uri != null) {
            displayFromUri(uri);
        } else {
            displayFromAsset(SAMPLE_FILE);
        }
    }

    private void closeLockedFile() {
        passwordHolder.password = null;
        if (uri != null) {
            releaseFilePermission(uri);
            uri = null;
            pageNumber = 0;
            displayFromAsset(SAMPLE_FILE);
        }
    }

    /** Jumps to a 1-based page number typed by the user, also accepting Bengali digits */
    private void goToPage(String text, int pageCount) {
        int page;
        try {
            page = Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            page = 0;
        }
        if (page < 1 || page > pageCount) {
            Toast.makeText(this, getString(R.string.toast_invalid_page, pageCount), Toast.LENGTH_SHORT).show();
            return;
        }
        pdfView.jumpTo(page - 1);
    }

    private void launchPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/pdf");
        try {
            filePickerLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.toast_pick_file_error, Toast.LENGTH_SHORT).show();
        }
    }

    /** Keeps access to a picked file after the app process is killed, so it can be restored */
    private void takeFilePermission(Uri fileUri) {
        try {
            getContentResolver().takePersistableUriPermission(fileUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            // not every provider offers lasting access, the file then stays readable until the app closes
            Log.w(TAG, "No persistable permission for " + fileUri, e);
        }
    }

    private void releaseFilePermission(Uri fileUri) {
        if (fileUri == null) {
            return;
        }
        try {
            getContentResolver().releasePersistableUriPermission(fileUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            // permission was never persisted
        }
    }

    private void displayFromAsset(String assetFileName) {
        pdfFileName = assetFileName;
        pdfView.fromAsset(assetFileName)
                .defaultPage(pageNumber)
                .onPageChange(this)
                .enableAnnotationRendering(true)
                .onLoad(this)
                .scrollHandle(new DefaultScrollHandle(this))
                .spacing(10)
                .onPageError(this)
                .onError(this::onLoadError)
                .password(passwordHolder.password)
                .pageFitPolicy(FitPolicy.BOTH)
                .load();
    }

    private void displayFromUri(Uri uri) {
        pdfFileName = getFileName(uri);
        pdfView.fromUri(uri)
                .defaultPage(pageNumber)
                .onPageChange(this)
                .enableAnnotationRendering(true)
                .onLoad(this)
                .scrollHandle(new DefaultScrollHandle(this))
                .spacing(10)
                .onPageError(this)
                .onError(this::onLoadError)
                .password(passwordHolder.password)
                .pageFitPolicy(FitPolicy.BOTH)
                .load();
    }

    /** A picked file can become unreadable, e.g. when its permission is lost after process death */
    private void onLoadError(Throwable t) {
        if (t instanceof PdfPasswordException) {
            // no password given yet, or the given one was wrong
            showPasswordDialog(passwordHolder.password != null);
            return;
        }
        Log.e(TAG, "Cannot load document", t);
        Toast.makeText(this, R.string.toast_load_error, Toast.LENGTH_LONG).show();
        if (uri != null) {
            releaseFilePermission(uri);
            uri = null;
            passwordHolder.password = null;
            pageNumber = 0;
            displayFromAsset(SAMPLE_FILE);
        }
    }

    private String getFileName(Uri uri) {
        String result = null;
        if ("content".equals(uri.getScheme())) {
            try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIndex >= 0) {
                        result = cursor.getString(nameIndex);
                    }
                }
            } catch (RuntimeException e) {
                // the file was deleted or access was revoked, loading it reports the error
                Log.w(TAG, "Cannot read the name of " + uri, e);
            }
        }
        if (result == null) {
            result = uri.getLastPathSegment();
        }
        return result;
    }

    @Override
    public void onPageChanged(int page, int pageCount) {
        pageNumber = page;
        setTitle(String.format("%s %s / %s", pdfFileName, page + 1, pageCount));
    }

    @Override
    public void loadComplete(int nbPages) {
        PdfDocument.Meta meta = pdfView.getDocumentMeta();
        Log.e(TAG, "title = " + meta.getTitle());
        Log.e(TAG, "author = " + meta.getAuthor());
        Log.e(TAG, "subject = " + meta.getSubject());
        Log.e(TAG, "keywords = " + meta.getKeywords());
        Log.e(TAG, "creator = " + meta.getCreator());
        Log.e(TAG, "producer = " + meta.getProducer());
        Log.e(TAG, "creationDate = " + meta.getCreationDate());
        Log.e(TAG, "modDate = " + meta.getModDate());

        printBookmarksTree(pdfView.getTableOfContents(), "-");
    }

    private void printBookmarksTree(List<PdfDocument.Bookmark> tree, String sep) {
        for (PdfDocument.Bookmark b : tree) {
            Log.e(TAG, String.format("%s %s, p %d", sep, b.getTitle(), b.getPageIdx()));
            if (b.hasChildren()) {
                printBookmarksTree(b.getChildren(), sep + "-");
            }
        }
    }

    @Override
    public void onPageError(int page, Throwable t) {
        Log.e(TAG, "Cannot load page " + page, t);
    }
}
