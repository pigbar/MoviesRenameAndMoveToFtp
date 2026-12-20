package com.pigbar.moviesfiles.utils;

import org.apache.commons.io.FileUtils;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

public class FtpUtil {
    private static final int BUFFER_SIZE = 1024 * 4;
    private static final Logger logger = Logger.getLogger(FtpUtil.class.getName());
    private static final int BASE_PERCENT = 10;
    private static final String START_UPLOADING_FILE = ">> start uploading file from %s to %s";
    private static final String UPLOADING_PERCENT = "--> uploading %s %s%%";
    private static final String FILE_UPLOADED_SUCCESS = ">> file was uploaded successfully.";
    private static final String FILE_RENAMED = "File/Directory renamed from %s to %s";
    private static final String CANNOT_RENAME_FILE = "Cannot rename file/directory from %s to %s";

    public static boolean uploadFile(FTPClient ftpClient, String remotePath, File localFile) {
        boolean success = false;
        try {
            String remoteFile = remotePath + File.separator + localFile.getName();
            FileInputStream inputStream;
            try {
                inputStream = new FileInputStream(localFile);
            } catch (FileNotFoundException ex) {
                // Unreadable local file (missing, or a name the JVM can't decode): skip it
                // instead of aborting the whole batch. The caller keeps the local file.
                logger.severe("Cannot read local file, skipping: " + localFile.getPath()
                        + " (" + ex.getMessage() + ")");
                return false;
            }
            logger.info(String.format(START_UPLOADING_FILE, localFile.getName(), remotePath));
            OutputStream outputStream = ftpClient.storeFileStream(remoteFile);
            if (outputStream == null) {
                inputStream.close();
                logger.severe(String.format("Cannot open remote file for writing (reply %d: %s): %s",
                        ftpClient.getReplyCode(), ftpClient.getReplyString().trim(), remoteFile));
                return false;
            }
            long fileSize = localFile.length();
            byte[] bytesIn = new byte[BUFFER_SIZE];
            int bytesRead = 0;
            long totalRead = 0;
            long timeStamp = System.currentTimeMillis();
            long currentTime = 0;
            int maxDiffTime = (int) (fileSize / (BUFFER_SIZE * BASE_PERCENT));
            maxDiffTime = (maxDiffTime > BUFFER_SIZE)? BUFFER_SIZE: Math.max(maxDiffTime, 2000);
            while ((bytesRead = inputStream.read(bytesIn)) > 0) {
                outputStream.write(bytesIn, 0, bytesRead);
                totalRead += bytesRead;
                long diffTime = currentTime - timeStamp;
                BigDecimal percent = BigDecimal.valueOf((float) totalRead / (float) fileSize * 100.f).setScale(2, RoundingMode.HALF_EVEN);
                if ((diffTime < 0 || diffTime > maxDiffTime) && (percent.intValue() > 0 && percent.remainder(BigDecimal.valueOf(BASE_PERCENT)).intValue() == 0)) {
                    logger.info(String.format(UPLOADING_PERCENT, localFile, percent));
                    timeStamp = System.currentTimeMillis();
                }
                currentTime = System.currentTimeMillis();
            }
            inputStream.close();
            outputStream.close();
            success = ftpClient.completePendingCommand();
            if (success) {
                logger.info(FILE_UPLOADED_SUCCESS);
            }
        } catch (IOException ex) {
            logger.severe("Error: " + ex.getMessage());
            throw new RuntimeException(ex);
        }
        return success;
    }

    public static FTPClient getConnectedClient(String url, int port, String user, String psw) {
        FTPClient ftp = new FTPClient();
        try {
            int reply;
            // Send/receive path names as UTF-8 so non-ASCII file names (e.g. accents
            // in subtitle files) are accepted by the server. Must be set before connect.
            ftp.setControlEncoding("UTF-8");
            ftp.setAutodetectUTF8(true);
            ftp.connect(url);//connect to FTP server
            ftp.login(user, psw);
            reply = ftp.getReplyCode();
            if (!FTPReply.isPositiveCompletion(reply)) {
                ftp.disconnect();
                throw new RuntimeException("Cannot get valid FtpClient");
            }
            // Ask the server to switch to UTF-8 path handling (harmless if unsupported).
            ftp.sendCommand("OPTS UTF8 ON");
            ftp.enterLocalPassiveMode();
            ftp.setFileTransferMode(FTP.STREAM_TRANSFER_MODE);
            ftp.setFileType(FTP.BINARY_FILE_TYPE);
            return ftp;
        } catch (IOException ex) {
            logger.severe("Error: " + ex.getMessage());
            throw new RuntimeException("Error getting valid FtpClient", ex);
        }
    }

    /**
     * Resolve the real remote directory for {@code subPath} (e.g. "data/Movies").
     * The router shares each USB partition under a device-named root that can change
     * between reboots or re-enumerations (/sda2, /sdb2, ...). This lists the FTP root
     * and returns "/&lt;mount&gt;/&lt;subPath&gt;" for the first mount whose first path
     * segment exists, falling back to {@code fallback} when nothing matches.
     */
    public static String resolveRemoteBase(FTPClient ftpClient, String subPath, String fallback) {
        String firstSegment = subPath.split("/")[0]; // e.g. "data"
        try {
            FTPFile[] roots = ftpClient.listFiles("/");
            for (FTPFile entry : roots) {
                if (entry == null || !entry.isDirectory()) {
                    continue;
                }
                String candidate = "/" + entry.getName() + "/" + firstSegment;
                if (ftpClient.changeWorkingDirectory(candidate)) {
                    ftpClient.changeWorkingDirectory("/");
                    return "/" + entry.getName() + "/" + subPath;
                }
            }
            ftpClient.changeWorkingDirectory("/");
        } catch (IOException ex) {
            logger.severe("Error resolving remote base: " + ex.getMessage());
        }
        return fallback;
    }

    public static boolean isExistPath(String workingPath, FTPClient ftpClient) {
        try {
            return ftpClient.changeWorkingDirectory(workingPath);
        } catch (IOException ex) {
            logger.severe("Error: " + ex.getMessage());
            throw new RuntimeException("Error in isExistPath", ex);
        }
    }

    public static boolean downFile(FTPClient ftp, String remotePath, String fileName, String localPath) {
        boolean success = false;
        try {
            ftp.changeWorkingDirectory(remotePath);
            FTPFile[] fs = ftp.listFiles();
            for (FTPFile ff : fs) {
                if (ff.getName().equals(fileName)) {
                    File localFile = new File(localPath + File.separator + ff.getName());
                    OutputStream is = Files.newOutputStream(localFile.toPath());
                    ftp.retrieveFile(ff.getName(), is);
                    is.close();
                }
            }
            success = true;
        } catch (IOException ex) {
            logger.severe("Error: " + ex.getMessage());
            throw new RuntimeException("Error downloading file", ex);
        }
        return success;
    }

    /**
     * Rename the movie file {@code rootDir} holds plus {@code rootDir} itself to match,
     * then do the same for every subdirectory underneath.
     *
     * <p>A folder is still assumed to hold at most one movie, and that movie is what gives
     * the folder its name — but a folder may also hold subdirectories, which are walked
     * regardless of where they appear in the listing.
     *
     * <p>The three steps are ordered deliberately: the movie file is renamed first, while
     * the working directory is still {@code rootDir} (its rename is relative); the children
     * are walked next; and {@code rootDir} is renamed last, because renaming it invalidates
     * the paths the recursion is built from.
     */
    public static void checkAndRenameFtpFilesInRootDir(String rootDir, List<String> filesExts, FTPClient ftpClient){
        if (!isExistPath(rootDir, ftpClient)) {
            return;
        }
        try {
            // Snapshot the listing: entries get renamed below and the recursion moves the
            // working directory around, so it cannot be re-read reliably mid-walk.
            FTPFile[] entries = ftpClient.listFiles();

            // 1. The movie file, if any, and the name it implies for this folder.
            String desiredDirName = null;
            for (FTPFile file : entries) {
                if (file.isDirectory()) {
                    continue;
                }
                String extension = FileNameUtil.getExtFromFileName(file.getName());
                if (!filesExts.contains(extension.toUpperCase())) {
                    continue;
                }
                String newFileName = FileNameUtil.formatFileName(file.getName());
                if (!newFileName.equalsIgnoreCase(file.getName())) {
                    if (ftpClient.rename(file.getName(), newFileName)) {
                        logger.info(String.format(FILE_RENAMED, file.getName(), newFileName));
                    } else {
                        // Leave the folder name alone as well, so folder and file cannot end
                        // up disagreeing. The subdirectories are still worth walking.
                        logger.info(String.format(CANNOT_RENAME_FILE, file.getName(), newFileName));
                        break;
                    }
                }
                desiredDirName = FileNameUtil.getFileNameWithOutExt(newFileName);
                break; // one movie per folder
            }

            // 2. Subdirectories, while rootDir still points at this folder.
            for (FTPFile file : entries) {
                if (!file.isDirectory() || ".".equals(file.getName()) || "..".equals(file.getName())) {
                    continue;
                }
                checkAndRenameFtpFilesInRootDir(rootDir + File.separator + file.getName(), filesExts, ftpClient);
            }

            // 3. This folder, now that nothing else depends on its path. An extras folder
            //    keeps its name for the same reason as in FileHandler.renameFilesInDirectory:
            //    Plex looks local extras up by folder name.
            String currentDirName = FileNameUtil.getLastMemberFromPath(rootDir);
            if (desiredDirName != null
                    && !FileNameUtil.isExtrasDirName(currentDirName)
                    && !currentDirName.equalsIgnoreCase(desiredDirName)) {
                String newPath = FileNameUtil.getParentPath(rootDir) + File.separator + desiredDirName;
                if (ftpClient.rename(rootDir, newPath)) {
                    logger.info(String.format(FILE_RENAMED, rootDir, desiredDirName));
                } else {
                    logger.info(String.format(CANNOT_RENAME_FILE, rootDir, desiredDirName));
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
