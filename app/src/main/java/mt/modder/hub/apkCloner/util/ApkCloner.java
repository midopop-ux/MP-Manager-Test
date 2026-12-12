
/*
 * ApkCloner - based on Android Manifest and resource.arsc package modification
 * Copyright 2025, developer-krushna
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 *     * Redistributions of source code must retain the above copyright
 * notice, this list of conditions and the following disclaimer.
 *     * Redistributions in binary form must reproduce the above
 * copyright notice, this list of conditions and the following disclaimer
 * in the documentation and/or other materials provided with the
 * distribution.
 *     * Neither the name of developer-krushna nor the names of its
 * contributors may be used to endorse or promote products derived from
 * this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
 * LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
 * A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
 * OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
 * SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
 * LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
 * DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
 * THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
 * OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.


 *     Please contact Krushna by email mt.modder.hub@gmail.com if you need
 *     additional information or have any questions
 */
 
package mt.modder.hub.apkCloner.util;

import android.content.Context;
import android.text.TextUtils;

import com.reandroid.apk.ApkModule;
import com.reandroid.archive.ZipEntryMap;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.feature.apk.ApkCoexistenceCloner;
import io.github.abdurazaaqmohammed.utils.ApkZipAlignUtil;

/*
 Author @developer-krushna
 Comments by ChatGPT
 */

public class ApkCloner {
	// Paths for APK files and temporary directory
	private String outApk; // Path for the output APK
	private String srcApk; // Path for the source APK
	private final ApkClonerCallBack mCallBack; // Callback interface for progress and messages
	private String newPackageName;

    public static String changeEndCharacter(final String text) {
        if (!(TextUtils.isEmpty(text))) {
            char lastChar = text.charAt(text.length() - 1);
            if (Character.isLowerCase(lastChar)) {
                String alphabet = "abcdefghijklmnopqrstuvwxyz";
                int replacementIndex = alphabet.indexOf(Character.toLowerCase(lastChar)) + 1;
                char replacementLetter = alphabet.charAt(replacementIndex % 26);
                return (text.substring(0, (text.length() - 1)) + replacementLetter);
            }
            if (Character.isDigit(lastChar)) {
                int lastDigit = Character.getNumericValue(lastChar);
                int nextDigit = (lastDigit + 1) % 10;
                return (text.substring((0), (text.length() - 1)) + nextDigit);
            }
            if (Character.isUpperCase(lastChar)) {
                String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
                int replacementIndex = alphabet.indexOf(Character.toUpperCase(lastChar)) + 1;
                char replacementLetter = alphabet.charAt(replacementIndex % 26);
                return (text.substring((0), (text.length() - 1)) + replacementLetter);
            }
        }
        return (text);
    }
    public ApkCloner(Context context, ApkClonerCallBack callback) {
		mCallBack = callback;
	}

	// Method to set paths for source APK, output APK, and temporary directory
	public void setPath(String input, String oldpkg, String newPkg) {
		srcApk = input;
		newPackageName = newPkg;
		String out = input.replaceFirst("(?i)\\.apk$", "_clone.apk");
		if (out.equals(input)) out = input + "_clone.apk";
		outApk = out;
	}

	public String getOutApk() {
		return outApk;
	}

	// Main method to process the APK
	public void processApk() throws Exception {
		File outFile = new File(outApk);
		File parentDir = outFile.getParentFile();
		File tempOut = parentDir != null
				? new File(parentDir, "." + outFile.getName() + ".tmp." + System.nanoTime())
				: new File(outApk + ".tmp." + System.nanoTime());
		try {
			mCallBack.onMessage("Processing AndroidManifest.xml");
			try (ApkModule module = ApkModule.loadApkFile(new File(srcApk))) {
				if (module.getAndroidManifest() == null) {
					throw new IOException("APK has no AndroidManifest.xml");
				}
				// Reuse the coexistence rewriter: package, provider authorities,
				// custom permissions, and relative component names.
				ApkCoexistenceCloner.CloneReport report =
						ApkCoexistenceCloner.cloneManifestForCoexistence(module, newPackageName);
				TableBlock table = module.getTableBlock();
				if (table != null) {
					String trimmedNewPkg = newPackageName.trim();
					List<PackageBlock> packages = new ArrayList<>();
					for (PackageBlock pkg : table.listPackages()) {
						packages.add(pkg);
					}
					boolean singlePkg = packages.size() == 1;
					for (PackageBlock pkg : packages) {
						if (singlePkg || (report.originalPackage != null
								&& report.originalPackage.equals(pkg.getName()))) {
							pkg.setName(trimmedNewPkg);
						}
					}
				}
				mCallBack.onMessage("Processing resources.arsc");

				// The clone is unsigned for now; drop stale V1/V2 signature data.
				ZipEntryMap archive = module.getZipEntryMap();
				archive.removeIf(Pattern.compile("(?i)^META-INF/(MANIFEST\\.MF|.*\\.(SF|RSA|DSA|EC))$"));
				archive.remove("stamp-cert-sha256");
				module.setApkSignatureBlock(null);

				String refresh = module.refreshTable();
				if (refresh != null) mCallBack.onMessage(refresh);
				mCallBack.onMessage("Writing APK...");
				module.writeApk(tempOut);
				for (String warning : report.validationWarnings) {
					mCallBack.onMessage("Warning: " + warning);
				}
			}
			ApkZipAlignUtil.ensureInstallable(tempOut);
			Files.move(tempOut.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
			mCallBack.onProgress(1, 1);
		} finally {
			if (tempOut.exists()) {
				tempOut.delete();
			}
		}
	}

	// Callback interface for progress and messages
	public interface ApkClonerCallBack {
		void onProgress(int progress, int total); // Progress update method
		void onMessage(String name); // Message notification method
	}
}

